package com.admin.service.impl;

import com.admin.common.dto.GostDto;
import com.alibaba.fastjson.JSONObject;
import com.admin.common.lang.R;
import com.admin.common.utils.GostUtil;
import com.admin.common.utils.WebSocketServer;
import com.admin.entity.Forward;
import com.admin.entity.MultiTunnelEndpoint;
import com.admin.entity.MultiTunnelGroup;
import com.admin.entity.Node;
import com.admin.entity.Tunnel;
import com.admin.entity.UserTunnel;
import com.admin.mapper.ForwardMapper;
import com.admin.mapper.MultiTunnelEndpointMapper;
import com.admin.mapper.MultiTunnelGroupMapper;
import com.admin.service.MultiForwardRuntimeService;
import com.admin.service.NodeService;
import com.admin.service.UserTunnelService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.stereotype.Service;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class MultiForwardRuntimeServiceImpl implements MultiForwardRuntimeService {

    private static final int PUBLISHED_STATUS = 1;
    private static final int ENDPOINT_ENABLED = 1;
    private static final String ROLE_ENTRY = "entry";
    private static final String ROLE_EXIT = "exit";
    private static final String GOST_OK = "OK";
    private static final String GOST_NOT_FOUND = "not found";

    @Resource
    private MultiTunnelGroupMapper groupMapper;

    @Resource
    private MultiTunnelEndpointMapper endpointMapper;

    @Resource
    private ForwardMapper forwardMapper;

    @Resource
    private NodeService nodeService;

    @Resource
    private UserTunnelService userTunnelService;

    @Override
    public Integer allocateRelayPort(Long tunnelId, Long excludeForwardId) {
        Topology topology = loadTopology(tunnelId, false);
        if (topology == null || topology.entries.isEmpty() || topology.exits.isEmpty()) {
            return null;
        }

        List<Node> relayNodes = new ArrayList<>();
        relayNodes.addAll(topology.entries.stream().map(RuntimeEndpoint::getNode).collect(Collectors.toList()));
        relayNodes.addAll(topology.exits.stream().map(RuntimeEndpoint::getNode).collect(Collectors.toList()));

        int rangeStart = relayNodes.stream().map(Node::getPortSta).filter(Objects::nonNull).max(Integer::compareTo).orElse(1000);
        int rangeEnd = relayNodes.stream().map(Node::getPortEnd).filter(Objects::nonNull).min(Integer::compareTo).orElse(65535);
        if (rangeStart > rangeEnd) {
            return null;
        }

        Set<Integer> usedPorts = new HashSet<>();
        QueryWrapper<Forward> query = new QueryWrapper<>();
        if (excludeForwardId != null) {
            query.ne("id", excludeForwardId);
        }
        for (Forward forward : forwardMapper.selectList(query)) {
            if (forward.getInPort() != null) {
                usedPorts.add(forward.getInPort());
            }
            if (forward.getOutPort() != null) {
                usedPorts.add(forward.getOutPort());
            }
        }

        for (int port = rangeStart; port <= rangeEnd; port++) {
            if (!usedPorts.contains(port)) {
                return port;
            }
        }
        return null;
    }

    @Override
    public R createRuntime(Forward forward, Tunnel tunnel, Integer limiter, UserTunnel userTunnel) {
        Topology topology = loadTopology(tunnel.getId(), true);
        if (topology == null) {
            return R.err("多入口/多出口方案未发布或配置不完整");
        }
        String disconnected = disconnectedNodes(topology);
        if (disconnected != null) {
            return R.err(disconnected);
        }

        String baseName = buildServiceName(forward, userTunnel);
        String exitName = baseName + "_exit";
        String entryName = baseName + "_entry";
        String gatewayName = baseName + "_gateway";
        List<RuntimeEndpoint> createdExits = new ArrayList<>();
        List<RuntimeEndpoint> createdEntries = new ArrayList<>();

        for (RuntimeEndpoint exit : topology.exits) {
            GostDto result = ensureRemoteService(
                    exit.node.getId(),
                    exitName,
                    forward.getOutPort(),
                    forward.getRemoteAddr(),
                    topology.group.getProtocol(),
                    forward.getStrategy(),
                    forward.getInterfaceName()
            );
            if (!isSuccess(result)) {
                rollbackCreate(topology, gatewayName, entryName, exitName, createdEntries, createdExits);
                return R.err("出口节点 " + exit.node.getName() + " 下发失败：" + resultMessage(result));
            }
            createdExits.add(exit);
        }

        Tunnel entryTunnel = buildRuntimeTunnel(topology.group);
        for (RuntimeEndpoint entry : topology.entries) {
            List<Map<String, Object>> exitTargets = buildTargets(
                    entry.node, topology.exits, forward.getOutPort()
            );
            GostDto chainResult = ensureChains(
                    entry.node.getId(), entryName, exitTargets,
                    topology.group.getProtocol(), topology.group.getStrategy()
            );
            if (!isSuccess(chainResult)) {
                rollbackCreate(topology, gatewayName, entryName, exitName, createdEntries, createdExits);
                return R.err("入口节点 " + entry.node.getName() + " 创建出口选择器失败：" + resultMessage(chainResult));
            }

            GostDto serviceResult = ensureEntryService(
                    entry.node.getId(), entryName, forward.getOutPort(),
                    forward.getRemoteAddr(), entryTunnel, forward.getStrategy()
            );
            if (!isSuccess(serviceResult)) {
                GostUtil.DeleteChains(entry.node.getId(), entryName);
                rollbackCreate(topology, gatewayName, entryName, exitName, createdEntries, createdExits);
                return R.err("入口节点 " + entry.node.getName() + " 创建中继服务失败：" + resultMessage(serviceResult));
            }
            createdEntries.add(entry);
        }

        // Direct-entry-pool mode has no unified gateway service. The client
        // fetches the pool JSON from the panel and dials one entry per new
        // business connection.
        if (isDirectEntryPool(topology)) {
            return R.ok();
        }

        List<Map<String, Object>> entryTargets = buildTargets(
                topology.gateway, topology.entries, forward.getOutPort()
        );
        GostDto gatewayResult = ensureGatewayService(
                topology.gateway.getId(), gatewayName, forward.getInPort(), limiter,
                topology.group.getTcpListenAddr(), topology.group.getUdpListenAddr(),
                entryTargets, topology.group.getStrategy()
        );
        if (!isSuccess(gatewayResult)) {
            rollbackCreate(topology, gatewayName, entryName, exitName, createdEntries, createdExits);
            return R.err("统一接入节点 " + topology.gateway.getName() + " 下发失败：" + resultMessage(gatewayResult));
        }
        return R.ok();
    }

    @Override
    public R migrateRuntimeScheme(
            Forward originalForward,
            Forward updatedForward,
            Tunnel originalTunnel,
            Tunnel targetTunnel,
            Integer originalLimiter,
            Integer targetLimiter,
            UserTunnel originalUserTunnel,
            UserTunnel targetUserTunnel
    ) {
        Topology targetTopology = loadTopology(targetTunnel.getId(), true);
        if (targetTopology == null) {
            return R.err("目标多入口/多出口方案未发布或配置不完整");
        }
        String disconnected = disconnectedNodes(targetTopology);
        if (disconnected != null) {
            return R.err(disconnected);
        }
        String portError = validateForwardPorts(updatedForward, targetTopology);
        if (portError != null) {
            return R.err(portError);
        }

        R deleteResult = deleteRuntime(originalForward, originalTunnel, originalUserTunnel);
        if (deleteResult.getCode() != 0) {
            R restoreResult = restoreRuntime(
                    originalForward, originalTunnel, originalLimiter, originalUserTunnel
            );
            return R.err(appendRollbackResult(
                    "原方案卸载失败：" + deleteResult.getMsg(), restoreResult
            ));
        }

        R createResult = createRuntime(updatedForward, targetTunnel, targetLimiter, targetUserTunnel);
        if (createResult.getCode() != 0) {
            deleteRuntime(updatedForward, targetTunnel, targetUserTunnel);
            R restoreResult = restoreRuntime(
                    originalForward, originalTunnel, originalLimiter, originalUserTunnel
            );
            return R.err(appendRollbackResult(
                    "切换到目标方案失败：" + createResult.getMsg(), restoreResult
            ));
        }

        if (!Integer.valueOf(1).equals(originalForward.getStatus())) {
            R pauseResult = pauseRuntime(updatedForward, targetTunnel, targetUserTunnel);
            if (pauseResult.getCode() != 0) {
                deleteRuntime(updatedForward, targetTunnel, targetUserTunnel);
                R restoreResult = restoreRuntime(
                        originalForward, originalTunnel, originalLimiter, originalUserTunnel
                );
                return R.err(appendRollbackResult(
                        "新方案保持暂停状态失败：" + pauseResult.getMsg(), restoreResult
                ));
            }
        }
        return R.ok("所属方案已切换，转发编号和端口保持不变");
    }

    @Override
    public R deleteRuntime(Forward forward, Tunnel tunnel, UserTunnel userTunnel) {
        Topology topology = loadTopology(tunnel.getId(), false);
        if (topology == null) {
            return R.err("多入口/多出口方案不存在");
        }
        String baseName = buildServiceName(forward, userTunnel);
        List<String> errors = new ArrayList<>();

        if (!isDirectEntryPool(topology)) {
            collectError(errors, topology.gateway.getName(), GostUtil.DeleteService(topology.gateway.getId(), baseName + "_gateway"));
        }
        for (RuntimeEndpoint entry : topology.entries) {
            collectError(errors, entry.node.getName(), GostUtil.DeleteService(entry.node.getId(), baseName + "_entry"));
            collectError(errors, entry.node.getName(), GostUtil.DeleteChains(entry.node.getId(), baseName + "_entry"));
        }
        for (RuntimeEndpoint exit : topology.exits) {
            collectError(errors, exit.node.getName(), GostUtil.DeleteRemoteService(exit.node.getId(), baseName + "_exit"));
        }
        return errors.isEmpty() ? R.ok() : R.err(String.join("；", errors));
    }

    @Override
    public R pauseRuntime(Forward forward, Tunnel tunnel, UserTunnel userTunnel) {
        return changeRuntimeStatus(forward, tunnel, userTunnel, true);
    }

    @Override
    public R resumeRuntime(Forward forward, Tunnel tunnel, UserTunnel userTunnel) {
        return changeRuntimeStatus(forward, tunnel, userTunnel, false);
    }

    /**
     * Apply a changed entry/exit member list to every existing forward of the
     * published tunnel. Service names and ports stay unchanged; only the
     * selectors and node-side relay services are adjusted.
     */
    @Override
    public R updateRuntimeTopology(Long tunnelId, List<Long> entryNodeIds, List<Long> exitNodeIds) {
        Topology current = loadTopology(tunnelId, true);
        if (current == null) {
            return R.err("多入口/多出口方案未发布或配置不完整");
        }

        Topology desired = buildTopology(current, entryNodeIds, exitNodeIds);
        if (desired == null) {
            return R.err("入口或出口节点不存在");
        }
        String disconnected = disconnectedNodes(desired);
        if (disconnected != null) {
            return R.err(disconnected);
        }

        List<Forward> forwards = forwardMapper.selectList(
                new QueryWrapper<Forward>().eq("tunnel_id", tunnelId)
        );
        String portError = validateRelayPorts(forwards, desired);
        if (portError != null) {
            return R.err(portError);
        }

        List<Forward> updated = new ArrayList<>();
        for (Forward forward : forwards) {
            UserTunnel userTunnel = findUserTunnel(forward, tunnelId);
            R result = reconfigureForward(forward, current, desired, userTunnel);
            if (result.getCode() != 0) {
                // Restore the current forward as well as all forwards already
                // updated. The restore path is idempotent and tolerates a
                // partially applied remote configuration.
                reconfigureForward(forward, desired, current, userTunnel);
                for (Forward previous : updated) {
                    reconfigureForward(previous, desired, current, findUserTunnel(previous, tunnelId));
                }
                return R.err("更新转发「" + forward.getName() + "」失败：" + result.getMsg());
            }
            updated.add(forward);
        }
        return R.ok("入口/出口已更新，现有转发和端口保持不变");
    }

    /**
     * Update only the final target used by every exit node. The gateway,
     * entry/exit selectors, service names and both allocated ports stay
     * unchanged. Successfully updated exits are restored to the original
     * target if a later exit fails.
     */
    @Override
    public R updateRuntimeTarget(
            Forward originalForward,
            Forward updatedForward,
            Tunnel tunnel,
            UserTunnel userTunnel
    ) {
        Topology topology = loadTopology(tunnel.getId(), true);
        if (topology == null) {
            return R.err("多入口/多出口方案未发布或配置不完整");
        }
        String disconnected = disconnectedNodes(topology);
        if (disconnected != null) {
            return R.err(disconnected);
        }

        String exitName = buildServiceName(originalForward, userTunnel) + "_exit";
        List<RuntimeEndpoint> updatedExits = new ArrayList<>();
        for (RuntimeEndpoint exit : topology.exits) {
            GostDto result = GostUtil.UpdateRemoteService(
                    exit.node.getId(),
                    exitName,
                    originalForward.getOutPort(),
                    updatedForward.getRemoteAddr(),
                    topology.group.getProtocol(),
                    updatedForward.getStrategy(),
                    updatedForward.getInterfaceName()
            );
            if (!isSuccess(result)) {
                rollbackRuntimeTarget(updatedExits, exitName, originalForward, topology);
                return R.err("出口节点 " + exit.node.getName() + " 更新落地目标失败：" + resultMessage(result));
            }
            if (!Integer.valueOf(1).equals(originalForward.getStatus())) {
                GostDto pauseResult = GostUtil.PauseRemoteService(exit.node.getId(), exitName);
                if (!isSuccess(pauseResult)) {
                    rollbackRuntimeTarget(updatedExits, exitName, originalForward, topology);
                    GostUtil.UpdateRemoteService(
                            exit.node.getId(), exitName, originalForward.getOutPort(),
                            originalForward.getRemoteAddr(), topology.group.getProtocol(),
                            originalForward.getStrategy(), originalForward.getInterfaceName()
                    );
                    GostUtil.PauseRemoteService(exit.node.getId(), exitName);
                    return R.err("出口节点 " + exit.node.getName() + " 保持暂停状态失败：" + resultMessage(pauseResult));
                }
            }
            updatedExits.add(exit);
        }
        return R.ok("落地目标已更新，原转发端口保持不变");
    }

    private void rollbackRuntimeTarget(
            List<RuntimeEndpoint> updatedExits,
            String exitName,
            Forward originalForward,
            Topology topology
    ) {
        for (RuntimeEndpoint exit : updatedExits) {
            GostUtil.UpdateRemoteService(
                    exit.node.getId(), exitName, originalForward.getOutPort(),
                    originalForward.getRemoteAddr(), topology.group.getProtocol(),
                    originalForward.getStrategy(), originalForward.getInterfaceName()
            );
            if (!Integer.valueOf(1).equals(originalForward.getStatus())) {
                GostUtil.PauseRemoteService(exit.node.getId(), exitName);
            }
        }
    }

    private R reconfigureForward(
            Forward forward,
            Topology source,
            Topology target,
            UserTunnel userTunnel
    ) {
        String baseName = buildServiceName(forward, userTunnel);
        String exitName = baseName + "_exit";
        String entryName = baseName + "_entry";
        String gatewayName = baseName + "_gateway";
        boolean active = Integer.valueOf(1).equals(forward.getStatus());
        Integer limiter = userTunnel == null ? null : userTunnel.getSpeedId();

        Map<Long, RuntimeEndpoint> sourceEntries = indexEndpoints(source.entries);
        Map<Long, RuntimeEndpoint> sourceExits = indexEndpoints(source.exits);
        Map<Long, RuntimeEndpoint> targetEntries = indexEndpoints(target.entries);
        Map<Long, RuntimeEndpoint> targetExits = indexEndpoints(target.exits);
        List<String> errors = new ArrayList<>();

        // Bring new exits online before any selector starts sending traffic to
        // them. Existing exit services are left untouched.
        for (Map.Entry<Long, RuntimeEndpoint> item : targetExits.entrySet()) {
            if (sourceExits.containsKey(item.getKey())) {
                continue;
            }
            GostDto result = ensureRemoteService(
                    item.getValue().node.getId(),
                    exitName,
                    forward.getOutPort(),
                    forward.getRemoteAddr(),
                    target.group.getProtocol(),
                    forward.getStrategy(),
                    forward.getInterfaceName()
            );
            if (!isSuccess(result)) {
                return R.err("新增出口节点 " + item.getValue().node.getName() + " 失败：" + resultMessage(result));
            }
            if (!active) {
                collectError(errors, item.getValue().node.getName(), GostUtil.PauseRemoteService(item.getValue().node.getId(), exitName));
            }
        }

        Tunnel entryTunnel = buildRuntimeTunnel(target.group);

        // Update existing entry selectors first, then add new entry relays.
        for (Map.Entry<Long, RuntimeEndpoint> item : targetEntries.entrySet()) {
            List<Map<String, Object>> exitTargets = buildTargets(
                    item.getValue().node, target.exits, forward.getOutPort()
            );
            if (sourceEntries.containsKey(item.getKey())) {
                GostDto result = GostUtil.UpdateMultiChains(
                        item.getValue().node.getId(), entryName, exitTargets,
                        target.group.getProtocol(), target.group.getStrategy(), null
                );
                if (!isSuccess(result)) {
                    return R.err("更新入口节点 " + item.getValue().node.getName() + " 失败：" + resultMessage(result));
                }
                continue;
            }

            GostDto chainResult = ensureChains(
                    item.getValue().node.getId(), entryName, exitTargets,
                    target.group.getProtocol(), target.group.getStrategy()
            );
            if (!isSuccess(chainResult)) {
                return R.err("新增入口节点 " + item.getValue().node.getName() + " 创建选择器失败：" + resultMessage(chainResult));
            }
            GostDto serviceResult = ensureEntryService(
                    item.getValue().node.getId(), entryName, forward.getOutPort(),
                    forward.getRemoteAddr(), entryTunnel, forward.getStrategy()
            );
            if (!isSuccess(serviceResult)) {
                return R.err("新增入口节点 " + item.getValue().node.getName() + " 创建中继失败：" + resultMessage(serviceResult));
            }
            if (!active) {
                collectError(errors, item.getValue().node.getName(), GostUtil.PauseService(item.getValue().node.getId(), entryName));
            }
        }

        if (!isDirectEntryPool(target)) {
            List<Map<String, Object>> entryTargets = buildTargets(
                    target.gateway, target.entries, forward.getOutPort()
            );
            GostDto gatewayResult = GostUtil.UpdateMultiEntryGatewayService(
                    target.gateway.getId(), gatewayName, forward.getInPort(), limiter,
                    target.group.getTcpListenAddr(), target.group.getUdpListenAddr(),
                    entryTargets, target.group.getStrategy()
            );
            if (!isSuccess(gatewayResult)) {
                return R.err("更新统一接入节点 " + target.gateway.getName() + " 失败：" + resultMessage(gatewayResult));
            }
            if (!active) {
                collectError(errors, target.gateway.getName(), GostUtil.PauseService(target.gateway.getId(), gatewayName));
            }
        }

        // Removed members are taken out of selectors before their old relay
        // services are cleaned up. A missing/offline old node is best-effort:
        // it cannot receive new connections once it is absent from the selector.
        for (Map.Entry<Long, RuntimeEndpoint> item : sourceEntries.entrySet()) {
            if (!targetEntries.containsKey(item.getKey())) {
                GostUtil.DeleteService(item.getValue().node.getId(), entryName);
                GostUtil.DeleteChains(item.getValue().node.getId(), entryName);
            }
        }
        for (Map.Entry<Long, RuntimeEndpoint> item : sourceExits.entrySet()) {
            if (!targetExits.containsKey(item.getKey())) {
                GostUtil.DeleteRemoteService(item.getValue().node.getId(), exitName);
            }
        }

        return errors.isEmpty() ? R.ok() : R.err(String.join("；", errors));
    }

    private GostDto ensureRemoteService(
            Long nodeId,
            String name,
            Integer outPort,
            String remoteAddr,
            String protocol,
            String strategy,
            String interfaceName
    ) {
        GostDto result = GostUtil.AddRemoteService(nodeId, name, outPort, remoteAddr, protocol, strategy, interfaceName);
        if (isSuccess(result) || !isAlreadyExists(result)) {
            return result;
        }
        return GostUtil.UpdateRemoteService(nodeId, name, outPort, remoteAddr, protocol, strategy, interfaceName);
    }

    private GostDto ensureChains(
            Long nodeId,
            String name,
            List<Map<String, Object>> exitTargets,
            String protocol,
            String strategy
    ) {
        GostDto result = GostUtil.AddMultiChains(nodeId, name, exitTargets, protocol, strategy, null);
        if (isSuccess(result) || !isAlreadyExists(result)) {
            return result;
        }
        return GostUtil.UpdateMultiChains(nodeId, name, exitTargets, protocol, strategy, null);
    }

    private GostDto ensureEntryService(
            Long nodeId,
            String name,
            Integer outPort,
            String remoteAddr,
            Tunnel tunnel,
            String strategy
    ) {
        GostDto result = GostUtil.AddService(nodeId, name, outPort, null, remoteAddr, 2, tunnel, strategy, null);
        if (isSuccess(result) || !isAlreadyExists(result)) {
            return result;
        }
        return GostUtil.UpdateService(nodeId, name, outPort, null, remoteAddr, 2, tunnel, strategy, null);
    }

    private GostDto ensureGatewayService(
            Long nodeId,
            String name,
            Integer inPort,
            Integer limiter,
            String tcpListenAddr,
            String udpListenAddr,
            List<Map<String, Object>> entryTargets,
            String strategy
    ) {
        GostDto result = GostUtil.AddMultiEntryGatewayService(
                nodeId, name, inPort, limiter, tcpListenAddr, udpListenAddr, entryTargets, strategy
        );
        if (isSuccess(result) || !isAlreadyExists(result)) {
            return result;
        }
        return GostUtil.UpdateMultiEntryGatewayService(
                nodeId, name, inPort, limiter, tcpListenAddr, udpListenAddr, entryTargets, strategy
        );
    }

    private R restoreRuntime(
            Forward forward,
            Tunnel tunnel,
            Integer limiter,
            UserTunnel userTunnel
    ) {
        R createResult = createRuntime(forward, tunnel, limiter, userTunnel);
        if (createResult.getCode() != 0) {
            return createResult;
        }
        if (!Integer.valueOf(1).equals(forward.getStatus())) {
            return pauseRuntime(forward, tunnel, userTunnel);
        }
        return R.ok();
    }

    private String appendRollbackResult(String message, R restoreResult) {
        if (restoreResult.getCode() == 0) {
            return message + "；已自动恢复原方案";
        }
        return message + "；原方案自动恢复失败：" + restoreResult.getMsg();
    }

    private Map<Long, RuntimeEndpoint> indexEndpoints(List<RuntimeEndpoint> endpoints) {
        return endpoints.stream().collect(Collectors.toMap(endpoint -> endpoint.node.getId(), Function.identity()));
    }

    private Topology buildTopology(Topology current, List<Long> entryNodeIds, List<Long> exitNodeIds) {
        Set<Long> ids = new HashSet<>();
        ids.addAll(entryNodeIds == null ? Collections.emptyList() : entryNodeIds);
        ids.addAll(exitNodeIds == null ? Collections.emptyList() : exitNodeIds);
        if (current.gateway != null) {
            ids.add(current.gateway.getId());
        }
        Map<Long, Node> nodes = nodeService.listByIds(ids).stream()
                .collect(Collectors.toMap(Node::getId, Function.identity()));
        if (nodes.size() != ids.size()) {
            return null;
        }

        List<RuntimeEndpoint> entries = toRuntimeEndpoints(entryNodeIds, nodes);
        List<RuntimeEndpoint> exits = toRuntimeEndpoints(exitNodeIds, nodes);
        if (entries.isEmpty() || exits.isEmpty()) {
            return null;
        }
        return new Topology(current.group, current.gateway, entries, exits);
    }

    private List<RuntimeEndpoint> toRuntimeEndpoints(List<Long> nodeIds, Map<Long, Node> nodes) {
        if (nodeIds == null) {
            return Collections.emptyList();
        }
        return new LinkedHashSet<>(nodeIds).stream()
                .filter(nodes::containsKey)
                .map(nodeId -> new RuntimeEndpoint(nodes.get(nodeId), 100))
                .collect(Collectors.toList());
    }

    private String validateRelayPorts(List<Forward> forwards, Topology topology) {
        for (Forward forward : forwards) {
            if (forward.getOutPort() == null) {
                continue;
            }
            for (RuntimeEndpoint endpoint : topology.entries) {
                if (!portContains(endpoint.node, forward.getOutPort())) {
                    return "入口节点 " + endpoint.node.getName() + " 不支持现有中继端口 " + forward.getOutPort();
                }
            }
            for (RuntimeEndpoint endpoint : topology.exits) {
                if (!portContains(endpoint.node, forward.getOutPort())) {
                    return "出口节点 " + endpoint.node.getName() + " 不支持现有中继端口 " + forward.getOutPort();
                }
            }
        }
        return null;
    }

    private String validateForwardPorts(Forward forward, Topology topology) {
        if (!isDirectEntryPool(topology) && !portContains(topology.gateway, forward.getInPort())) {
            return "统一接入节点 " + topology.gateway.getName()
                    + " 不支持原入口端口 " + forward.getInPort();
        }
        if (forward.getOutPort() == null) {
            return "原转发缺少中继端口，不能切换所属方案";
        }
        for (RuntimeEndpoint endpoint : topology.entries) {
            if (!portContains(endpoint.node, forward.getOutPort())) {
                return "入口节点 " + endpoint.node.getName()
                        + " 不支持原中继端口 " + forward.getOutPort();
            }
        }
        for (RuntimeEndpoint endpoint : topology.exits) {
            if (!portContains(endpoint.node, forward.getOutPort())) {
                return "出口节点 " + endpoint.node.getName()
                        + " 不支持原中继端口 " + forward.getOutPort();
            }
        }
        return null;
    }

    private boolean portContains(Node node, Integer port) {
        return port != null
                && node.getPortSta() != null
                && node.getPortEnd() != null
                && port >= node.getPortSta()
                && port <= node.getPortEnd();
    }

    private UserTunnel findUserTunnel(Forward forward, Long tunnelId) {
        return userTunnelService.getOne(new QueryWrapper<UserTunnel>()
                .eq("user_id", forward.getUserId())
                .eq("tunnel_id", tunnelId)
                .last("LIMIT 1"));
    }

    @Override
    public R diagnoseRuntime(Forward forward, Tunnel tunnel) {
        Topology topology = loadTopology(tunnel.getId(), true);
        if (topology == null) {
            return R.err("多入口/多出口方案未发布或配置不完整");
        }

        List<Map<String, Object>> results = new ArrayList<>();
        if (!isDirectEntryPool(topology)) {
            for (RuntimeEndpoint entry : topology.entries) {
                results.add(tcpPing(
                        topology.gateway,
                        resolveTargetAddress(topology.gateway, entry.node),
                        forward.getOutPort(),
                        "统一接入->入口"
                ));
            }
        }
        for (RuntimeEndpoint entry : topology.entries) {
            for (RuntimeEndpoint exit : topology.exits) {
                results.add(tcpPing(
                        entry.node,
                        resolveTargetAddress(entry.node, exit.node),
                        forward.getOutPort(),
                        "入口->出口"
                ));
            }
        }
        for (RuntimeEndpoint exit : topology.exits) {
            for (String address : forward.getRemoteAddr().split(",")) {
                HostPort target = parseHostPort(address.trim());
                if (target == null) {
                    return R.err("无法解析目标地址：" + address);
                }
                results.add(tcpPing(exit.node, target.host, target.port, "出口->目标"));
            }
        }

        Map<String, Object> report = new LinkedHashMap<>();
        report.put("forwardId", forward.getId());
        report.put("forwardName", forward.getName());
        report.put("tunnelType", "多入口/多出口");
        report.put("results", results);
        report.put("timestamp", System.currentTimeMillis());
        return R.ok(report);
    }

    private R changeRuntimeStatus(Forward forward, Tunnel tunnel, UserTunnel userTunnel, boolean pause) {
        Topology topology = loadTopology(tunnel.getId(), true);
        if (topology == null) {
            return R.err("多入口/多出口方案未发布或配置不完整");
        }
        String disconnected = disconnectedNodes(topology);
        if (disconnected != null) {
            return R.err(disconnected);
        }

        String baseName = buildServiceName(forward, userTunnel);
        List<String> errors = new ArrayList<>();
        if (!isDirectEntryPool(topology)) {
            GostDto gatewayResult = pause
                    ? GostUtil.PauseService(topology.gateway.getId(), baseName + "_gateway")
                    : GostUtil.ResumeService(topology.gateway.getId(), baseName + "_gateway");
            collectError(errors, topology.gateway.getName(), gatewayResult);
        }

        for (RuntimeEndpoint entry : topology.entries) {
            GostDto result = pause
                    ? GostUtil.PauseService(entry.node.getId(), baseName + "_entry")
                    : GostUtil.ResumeService(entry.node.getId(), baseName + "_entry");
            collectError(errors, entry.node.getName(), result);
        }
        for (RuntimeEndpoint exit : topology.exits) {
            GostDto result = pause
                    ? GostUtil.PauseRemoteService(exit.node.getId(), baseName + "_exit")
                    : GostUtil.ResumeRemoteService(exit.node.getId(), baseName + "_exit");
            collectError(errors, exit.node.getName(), result);
        }
        return errors.isEmpty() ? R.ok() : R.err(String.join("；", errors));
    }

    private void rollbackCreate(
            Topology topology,
            String gatewayName,
            String entryName,
            String exitName,
            List<RuntimeEndpoint> entries,
            List<RuntimeEndpoint> exits
    ) {
        if (topology.gateway != null) {
            GostUtil.DeleteService(topology.gateway.getId(), gatewayName);
        }
        for (RuntimeEndpoint entry : entries) {
            GostUtil.DeleteService(entry.node.getId(), entryName);
            GostUtil.DeleteChains(entry.node.getId(), entryName);
        }
        for (RuntimeEndpoint exit : exits) {
            GostUtil.DeleteRemoteService(exit.node.getId(), exitName);
        }
    }

    private Topology loadTopology(Long tunnelId, boolean requirePublished) {
        MultiTunnelGroup group = groupMapper.selectOne(
                new QueryWrapper<MultiTunnelGroup>().eq("tunnel_id", tunnelId).last("LIMIT 1")
        );
        if (group == null || (!isDirectEntryPool(group) && group.getGatewayNodeId() == null)) {
            return null;
        }
        if (requirePublished && (group.getStatus() == null
                || (group.getStatus() != PUBLISHED_STATUS && group.getStatus() != 2))) {
            return null;
        }

        List<MultiTunnelEndpoint> endpoints = endpointMapper.selectList(
                new QueryWrapper<MultiTunnelEndpoint>()
                        .eq("group_id", group.getId())
                        .eq("status", ENDPOINT_ENABLED)
                        .orderByAsc("role", "priority", "id")
        );
        Set<Long> nodeIds = endpoints.stream().map(MultiTunnelEndpoint::getNodeId).collect(Collectors.toSet());
        if (group.getGatewayNodeId() != null) {
            nodeIds.add(group.getGatewayNodeId());
        }
        Map<Long, Node> nodes = nodeIds.isEmpty()
                ? Collections.emptyMap()
                : nodeService.listByIds(nodeIds).stream().collect(Collectors.toMap(Node::getId, Function.identity()));
        Node gateway = nodes.get(group.getGatewayNodeId());
        if (gateway == null && !isDirectEntryPool(group)) {
            return null;
        }

        List<RuntimeEndpoint> entries = toRuntimeEndpoints(endpoints, ROLE_ENTRY, nodes);
        List<RuntimeEndpoint> exits = toRuntimeEndpoints(endpoints, ROLE_EXIT, nodes);
        if (entries.isEmpty() || exits.isEmpty()) {
            return null;
        }
        return new Topology(group, gateway, entries, exits);
    }

    private List<RuntimeEndpoint> toRuntimeEndpoints(
            List<MultiTunnelEndpoint> endpoints,
            String role,
            Map<Long, Node> nodes
    ) {
        return endpoints.stream()
                .filter(endpoint -> role.equals(endpoint.getRole()))
                .filter(endpoint -> nodes.containsKey(endpoint.getNodeId()))
                .map(endpoint -> new RuntimeEndpoint(
                        nodes.get(endpoint.getNodeId()),
                        endpoint.getWeight() == null || endpoint.getWeight() <= 0 ? 1 : endpoint.getWeight()
                ))
                .collect(Collectors.toList());
    }

    private List<Map<String, Object>> buildTargets(
            Node sourceNode,
            List<RuntimeEndpoint> endpoints,
            Integer port
    ) {
        List<Map<String, Object>> targets = new ArrayList<>();
        for (RuntimeEndpoint endpoint : endpoints) {
            Map<String, Object> target = new LinkedHashMap<>();
            target.put("address", formatAddress(resolveTargetAddress(sourceNode, endpoint.node), port));
            target.put("weight", endpoint.weight);
            targets.add(target);
        }
        return targets;
    }

    private Tunnel buildRuntimeTunnel(MultiTunnelGroup group) {
        Tunnel tunnel = new Tunnel();
        tunnel.setTcpListenAddr(group.getTcpListenAddr());
        tunnel.setUdpListenAddr(group.getUdpListenAddr());
        tunnel.setProtocol(group.getProtocol());
        return tunnel;
    }

    private String disconnectedNodes(Topology topology) {
        List<String> disconnected = new ArrayList<>();
        if (topology.gateway != null && !WebSocketServer.isNodeConnected(topology.gateway.getId())) {
            disconnected.add(topology.gateway.getName());
        }
        topology.entries.stream()
                .map(RuntimeEndpoint::getNode)
                .filter(node -> !WebSocketServer.isNodeConnected(node.getId()))
                .map(Node::getName)
                .forEach(disconnected::add);
        topology.exits.stream()
                .map(RuntimeEndpoint::getNode)
                .filter(node -> !WebSocketServer.isNodeConnected(node.getId()))
                .map(Node::getName)
                .forEach(disconnected::add);
        if (disconnected.isEmpty()) {
            return null;
        }
        return "以下节点没有连接当前测试新站：" + String.join("、", disconnected);
    }

    private boolean isDirectEntryPool(Topology topology) {
        return topology != null && isDirectEntryPool(topology.group);
    }

    private boolean isDirectEntryPool(MultiTunnelGroup group) {
        return group != null && Boolean.TRUE.equals(group.getDirectEntryPool());
    }

    private String buildServiceName(Forward forward, UserTunnel userTunnel) {
        long userTunnelId = userTunnel == null ? 0 : userTunnel.getId();
        return "mlb_" + forward.getId() + "_" + forward.getUserId() + "_" + userTunnelId;
    }

    private String resolveNodeAddress(Node node) {
        if (node.getIp() != null && !node.getIp().trim().isEmpty()) {
            return node.getIp().trim();
        }
        return node.getServerIp();
    }

    private String resolveTargetAddress(Node sourceNode, Node targetNode) {
        if (sourceNode != null
                && sourceNode.getId() != null
                && sourceNode.getId().equals(targetNode.getId())) {
            return "127.0.0.1";
        }
        return resolveNodeAddress(targetNode);
    }

    private String formatAddress(String host, Integer port) {
        if (host != null && host.contains(":") && !host.startsWith("[")) {
            return "[" + host + "]:" + port;
        }
        return host + ":" + port;
    }

    private Map<String, Object> tcpPing(Node node, String targetIp, int targetPort, String description) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("nodeId", node.getId());
        result.put("nodeName", node.getName());
        result.put("targetIp", targetIp);
        result.put("targetPort", targetPort);
        result.put("description", description);
        result.put("timestamp", System.currentTimeMillis());

        JSONObject request = new JSONObject();
        request.put("ip", targetIp);
        request.put("port", targetPort);
        request.put("count", 2);
        request.put("timeout", 3000);
        GostDto response = WebSocketServer.send_msg(node.getId(), request, "TcpPing");
        if (response == null || !GOST_OK.equals(response.getMsg())) {
            result.put("success", false);
            result.put("message", resultMessage(response));
            result.put("averageTime", -1.0);
            result.put("packetLoss", 100.0);
            return result;
        }

        try {
            if (response.getData() == null) {
                throw new IllegalStateException("节点没有返回TCP诊断数据");
            }
            JSONObject data = response.getData() instanceof JSONObject
                    ? (JSONObject) response.getData()
                    : JSONObject.parseObject(JSONObject.toJSONString(response.getData()));
            if (!data.containsKey("success")) {
                throw new IllegalStateException("节点返回的TCP诊断数据不完整");
            }
            boolean success = data.getBooleanValue("success");
            result.put("success", success);
            result.put("message", success ? "TCP连接成功" : data.getString("errorMessage"));
            result.put("averageTime", data.getDoubleValue("averageTime"));
            result.put("packetLoss", data.getDoubleValue("packetLoss"));
        } catch (Exception exception) {
            result.put("success", false);
            result.put("message", "诊断响应无效：" + exception.getMessage());
            result.put("averageTime", -1.0);
            result.put("packetLoss", 100.0);
        }
        return result;
    }

    private HostPort parseHostPort(String address) {
        if (address.startsWith("[")) {
            int closing = address.indexOf(']');
            if (closing > 1 && closing + 2 < address.length() && address.charAt(closing + 1) == ':') {
                try {
                    return new HostPort(address.substring(1, closing), Integer.parseInt(address.substring(closing + 2)));
                } catch (NumberFormatException ignored) {
                    return null;
                }
            }
            return null;
        }
        int separator = address.lastIndexOf(':');
        if (separator <= 0 || separator + 1 >= address.length()) {
            return null;
        }
        try {
            return new HostPort(address.substring(0, separator), Integer.parseInt(address.substring(separator + 1)));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private boolean isSuccess(GostDto result) {
        return result != null && GOST_OK.equals(result.getMsg());
    }

    private boolean isSuccessOrMissing(GostDto result) {
        String message = resultMessage(result);
        return GOST_OK.equals(message) || message.toLowerCase().contains(GOST_NOT_FOUND);
    }

    private boolean isAlreadyExists(GostDto result) {
        String message = resultMessage(result).toLowerCase();
        return message.contains("already exists") || message.contains("已存在");
    }

    private String resultMessage(GostDto result) {
        return result == null || result.getMsg() == null ? "节点无响应" : result.getMsg();
    }

    private void collectError(List<String> errors, String nodeName, GostDto result) {
        if (!isSuccessOrMissing(result)) {
            errors.add(nodeName + "：" + resultMessage(result));
        }
    }

    private static final class Topology {
        private final MultiTunnelGroup group;
        private final Node gateway;
        private final List<RuntimeEndpoint> entries;
        private final List<RuntimeEndpoint> exits;

        private Topology(MultiTunnelGroup group, Node gateway, List<RuntimeEndpoint> entries, List<RuntimeEndpoint> exits) {
            this.group = group;
            this.gateway = gateway;
            this.entries = entries;
            this.exits = exits;
        }
    }

    private static final class RuntimeEndpoint {
        private final Node node;
        private final int weight;

        private RuntimeEndpoint(Node node, int weight) {
            this.node = node;
            this.weight = weight;
        }

        private Node getNode() {
            return node;
        }
    }

    private static final class HostPort {
        private final String host;
        private final int port;

        private HostPort(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }
}
