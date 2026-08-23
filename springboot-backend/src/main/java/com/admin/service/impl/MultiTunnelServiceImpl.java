package com.admin.service.impl;

import com.admin.common.dto.MultiTunnelGroupDto;
import com.admin.common.lang.R;
import com.admin.common.utils.WebSocketServer;
import com.admin.entity.Forward;
import com.admin.entity.MultiTunnelEndpoint;
import com.admin.entity.MultiTunnelGroup;
import com.admin.entity.Node;
import com.admin.entity.Tunnel;
import com.admin.entity.UserTunnel;
import com.admin.mapper.MultiTunnelEndpointMapper;
import com.admin.mapper.MultiTunnelGroupMapper;
import com.admin.service.MultiTunnelService;
import com.admin.service.NodeService;
import com.admin.service.ForwardService;
import com.admin.service.MultiForwardRuntimeService;
import com.admin.service.TunnelService;
import com.admin.service.UserTunnelService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.UpdateWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class MultiTunnelServiceImpl implements MultiTunnelService {

    private static final int DRAFT_STATUS = 0;
    private static final int PUBLISHED_STATUS = 1;
    private static final int STOPPED_STATUS = 2;
    private static final int ENDPOINT_ENABLED = 1;
    private static final int MULTI_TUNNEL_TYPE = 3;
    private static final String ROLE_ENTRY = "entry";
    private static final String ROLE_EXIT = "exit";
    private static final Set<String> ALLOWED_STRATEGIES = Set.of("failover", "round_robin", "weighted");
    private static final Set<String> ALLOWED_PROTOCOLS = Set.of("tls", "wss", "tcp", "mtls", "mwss", "mtcp");

    @Resource
    private MultiTunnelGroupMapper groupMapper;

    @Resource
    private MultiTunnelEndpointMapper endpointMapper;

    @Resource
    private NodeService nodeService;

    @Resource
    private TunnelService tunnelService;

    @Resource
    private ForwardService forwardService;

    @Resource
    private UserTunnelService userTunnelService;

    @Resource
    private MultiForwardRuntimeService multiForwardRuntimeService;

    @Override
    public R listDrafts() {
        List<MultiTunnelGroup> groups = groupMapper.selectList(
                new QueryWrapper<MultiTunnelGroup>().orderByDesc("id")
        );
        if (groups.isEmpty()) {
            return R.ok(Collections.emptyList());
        }

        List<Long> groupIds = groups.stream().map(MultiTunnelGroup::getId).collect(Collectors.toList());
        List<MultiTunnelEndpoint> endpoints = endpointMapper.selectList(
                new QueryWrapper<MultiTunnelEndpoint>()
                        .in("group_id", groupIds)
                        .orderByAsc("role", "priority", "id")
        );

        Set<Long> nodeIds = endpoints.stream()
                .map(MultiTunnelEndpoint::getNodeId)
                .collect(Collectors.toSet());
        groups.stream()
                .map(MultiTunnelGroup::getGatewayNodeId)
                .filter(java.util.Objects::nonNull)
                .forEach(nodeIds::add);
        Map<Long, Node> nodesById = nodeIds.isEmpty()
                ? Collections.emptyMap()
                : nodeService.listByIds(nodeIds).stream()
                .collect(Collectors.toMap(Node::getId, Function.identity()));

        Map<Long, List<MultiTunnelEndpoint>> endpointsByGroup = endpoints.stream()
                .collect(Collectors.groupingBy(MultiTunnelEndpoint::getGroupId));

        List<Map<String, Object>> result = groups.stream()
                .map(group -> buildGroupView(group, endpointsByGroup.getOrDefault(group.getId(), Collections.emptyList()), nodesById))
                .collect(Collectors.toList());
        return R.ok(result);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R createDraft(MultiTunnelGroupDto dto) {
        String validationError = validateDto(dto, null);
        if (validationError != null) {
            return R.err(validationError);
        }

        long now = System.currentTimeMillis();
        MultiTunnelGroup group = buildGroup(dto, now);
        group.setStatus(DRAFT_STATUS);
        group.setCreatedTime(now);
        groupMapper.insert(group);
        insertEndpoints(group.getId(), dto, now);
        return R.ok("多入口/多出口草稿已保存");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R updateDraft(MultiTunnelGroupDto dto) {
        if (dto.getId() == null) {
            return R.err("草稿ID不能为空");
        }

        MultiTunnelGroup existing = groupMapper.selectById(dto.getId());
        if (existing == null) {
            return R.err("草稿不存在");
        }
        String validationError = validateDto(dto, dto.getId());
        if (validationError != null) {
            return R.err(validationError);
        }

        boolean hasRuntimeTunnel = existing.getTunnelId() != null;
        if (hasRuntimeTunnel && Objects.equals(existing.getStatus(), PUBLISHED_STATUS)) {
            return R.err("请先停止发布，再调整入口或出口节点");
        }
        if (hasRuntimeTunnel && Objects.equals(existing.getStatus(), STOPPED_STATUS)) {
            String immutableError = validatePublishedChanges(existing, dto);
            if (immutableError != null) {
                return R.err(immutableError);
            }
            String portError = validateExistingForwardPorts(
                    existing.getTunnelId(), dto.getEntryNodeIds(), dto.getExitNodeIds()
            );
            if (portError != null) {
                return R.err(portError);
            }

            long now = System.currentTimeMillis();
            replaceEndpoints(dto.getId(), dto, now);
            Node firstExit = nodeService.getNodeById(dto.getExitNodeIds().get(0));
            tunnelService.update(new UpdateWrapper<Tunnel>()
                    .eq("id", existing.getTunnelId())
                    .set("out_node_id", firstExit.getId())
                    .set("out_ip", resolveNodeAddress(firstExit))
                    .set("updated_time", now));
            groupMapper.update(null, new UpdateWrapper<MultiTunnelGroup>()
                    .eq("id", dto.getId())
                    .set("strategy", dto.getStrategy())
                    .set("updated_time", now));
            return R.ok("节点调整已保存，请恢复发布后应用到现有转发");
        }

        long now = System.currentTimeMillis();
        MultiTunnelGroup update = buildGroup(dto, now);
        update.setId(dto.getId());
        update.setUpdatedTime(now);
        groupMapper.updateById(update);

        replaceEndpoints(dto.getId(), dto, now);
        return R.ok("草稿已更新");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R deleteDraft(Long id) {
        MultiTunnelGroup existing = groupMapper.selectById(id);
        if (existing == null) {
            return R.err("草稿不存在");
        }
        if (existing.getStatus() == null || existing.getStatus() != DRAFT_STATUS) {
            return R.err("只有草稿可以删除");
        }

        endpointMapper.delete(new QueryWrapper<MultiTunnelEndpoint>().eq("group_id", id));
        groupMapper.deleteById(id);
        return R.ok("草稿已删除");
    }

    @Override
    public R validateDraft(MultiTunnelGroupDto dto) {
        String validationError = validateDto(dto, dto.getId());
        if (validationError != null) {
            return R.err(validationError);
        }

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("entryCount", new LinkedHashSet<>(dto.getEntryNodeIds()).size());
        result.put("exitCount", new LinkedHashSet<>(dto.getExitNodeIds()).size());
        result.put("strategy", dto.getStrategy());
        result.put("message", "方案校验通过，可以发布");
        return R.ok(result);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R publish(Long id) {
        MultiTunnelGroup group = groupMapper.selectById(id);
        if (group == null) {
            return R.err("方案不存在");
        }
        if (group.getStatus() != null && group.getStatus() == PUBLISHED_STATUS) {
            return R.err("方案已经发布");
        }
        if (group.getStatus() != null && group.getStatus() == STOPPED_STATUS && group.getTunnelId() != null) {
            return resumePublication(id);
        }
        List<MultiTunnelEndpoint> endpoints = endpointMapper.selectList(
                new QueryWrapper<MultiTunnelEndpoint>()
                        .eq("group_id", id)
                        .eq("status", ENDPOINT_ENABLED)
                        .orderByAsc("role", "priority", "id")
        );
        List<MultiTunnelEndpoint> entries = endpoints.stream()
                .filter(endpoint -> ROLE_ENTRY.equals(endpoint.getRole()))
                .collect(Collectors.toList());
        List<MultiTunnelEndpoint> exits = endpoints.stream()
                .filter(endpoint -> ROLE_EXIT.equals(endpoint.getRole()))
                .collect(Collectors.toList());
        if (entries.isEmpty() || exits.isEmpty()) {
            return R.err("发布至少需要一个入口节点和一个出口节点");
        }

        Set<Long> nodeIds = endpoints.stream().map(MultiTunnelEndpoint::getNodeId).collect(Collectors.toSet());
        if (group.getGatewayNodeId() != null) {
            nodeIds.add(group.getGatewayNodeId());
        }
        Map<Long, Node> nodesById = nodeService.listByIds(nodeIds).stream()
                .collect(Collectors.toMap(Node::getId, Function.identity()));
        if (nodesById.size() != nodeIds.size()) {
            return R.err("部分节点不存在，请重新编辑方案");
        }

        List<String> disconnectedNodes = nodeIds.stream()
                .filter(nodeId -> !WebSocketServer.isNodeConnected(nodeId))
                .map(nodeId -> nodesById.get(nodeId).getName())
                .collect(Collectors.toList());
        if (!disconnectedNodes.isEmpty()) {
            return R.err("以下节点没有连接当前测试新站，不能发布：" + String.join("、", disconnectedNodes));
        }

        if (tunnelService.count(new QueryWrapper<Tunnel>().eq("name", group.getName())) > 0) {
            return R.err("已有同名隧道，请先修改方案名称");
        }

        Node gateway = group.getGatewayNodeId() == null ? null : nodesById.get(group.getGatewayNodeId());
        Node firstExit = nodesById.get(exits.get(0).getNodeId());
        long now = System.currentTimeMillis();

        Tunnel tunnel = new Tunnel();
        tunnel.setName(group.getName());
        Node firstEntry = nodesById.get(entries.get(0).getNodeId());
        tunnel.setInNodeId(gateway == null ? firstEntry.getId() : gateway.getId());
        tunnel.setInIp(resolveNodeAddress(gateway == null ? firstEntry : gateway));
        tunnel.setOutNodeId(firstExit.getId());
        tunnel.setOutIp(resolveNodeAddress(firstExit));
        tunnel.setType(MULTI_TUNNEL_TYPE);
        tunnel.setFlow(group.getFlow());
        tunnel.setProtocol(group.getProtocol());
        tunnel.setTrafficRatio(group.getTrafficRatio());
        tunnel.setTcpListenAddr(group.getTcpListenAddr());
        tunnel.setUdpListenAddr(group.getUdpListenAddr());
        tunnel.setStatus(1);
        tunnel.setCreatedTime(now);
        tunnel.setUpdatedTime(now);
        if (!tunnelService.save(tunnel)) {
            return R.err("创建运行隧道失败");
        }

        group.setTunnelId(tunnel.getId());
        group.setStatus(PUBLISHED_STATUS);
        group.setPublishedTime(now);
        if (group.getEntryPoolToken() == null || group.getEntryPoolToken().isBlank()) {
            group.setEntryPoolToken(UUID.randomUUID().toString().replace("-", ""));
        }
        group.setUpdatedTime(now);
        groupMapper.updateById(group);

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("groupId", group.getId());
        result.put("tunnelId", tunnel.getId());
        result.put("message", "方案已发布，现在可以在转发管理中选择");
        return R.ok(result);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R stopPublication(Long id) {
        MultiTunnelGroup group = groupMapper.selectById(id);
        if (group == null) {
            return R.err("方案不存在");
        }
        if (group.getStatus() == null || group.getStatus() != PUBLISHED_STATUS || group.getTunnelId() == null) {
            return R.err("方案尚未发布");
        }

        Tunnel tunnel = tunnelService.getById(group.getTunnelId());
        if (tunnel == null) {
            return R.err("方案对应的运行隧道不存在");
        }

        List<Forward> forwards = forwardService.list(
                new QueryWrapper<Forward>().eq("tunnel_id", group.getTunnelId()).orderByAsc("id")
        );
        List<ForwardRuntimeContext> unloaded = new ArrayList<>();
        for (Forward forward : forwards) {
            ForwardRuntimeContext context = buildRuntimeContext(forward, tunnel);
            R deleteResult = multiForwardRuntimeService.deleteRuntime(forward, tunnel, context.userTunnel);
            if (deleteResult.getCode() != 0) {
                List<ForwardRuntimeContext> rollbackTargets = new ArrayList<>(unloaded);
                rollbackTargets.add(context);
                String rollbackError = restoreRuntimes(rollbackTargets, tunnel);
                return R.err("停止转发「" + forward.getName() + "」失败：" + deleteResult.getMsg()
                        + appendRollbackMessage(rollbackError, "已自动恢复原运行状态"));
            }
            unloaded.add(context);
        }

        long now = System.currentTimeMillis();
        boolean tunnelUpdated = tunnelService.update(new UpdateWrapper<Tunnel>()
                .eq("id", group.getTunnelId())
                .set("status", 0)
                .set("updated_time", now));
        boolean groupUpdated = groupMapper.update(null, new UpdateWrapper<MultiTunnelGroup>()
                .eq("id", id)
                .set("status", STOPPED_STATUS)
                .set("updated_time", now)) > 0;
        if (!tunnelUpdated || !groupUpdated) {
            tunnelService.update(new UpdateWrapper<Tunnel>()
                    .eq("id", group.getTunnelId()).set("status", 1).set("updated_time", now));
            groupMapper.update(null, new UpdateWrapper<MultiTunnelGroup>()
                    .eq("id", id).set("status", PUBLISHED_STATUS).set("updated_time", now));
            String rollbackError = restoreRuntimes(unloaded, tunnel);
            return R.err("保存停止状态失败" + appendRollbackMessage(rollbackError, "已自动恢复原运行状态"));
        }
        return R.ok("方案已停止，现有转发已暂停；现在可以调整入口或出口节点");
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R resumePublication(Long id) {
        MultiTunnelGroup group = groupMapper.selectById(id);
        if (group == null || group.getTunnelId() == null || !Objects.equals(group.getStatus(), STOPPED_STATUS)) {
            return R.err("方案当前不是停止状态");
        }

        Tunnel tunnel = tunnelService.getById(group.getTunnelId());
        if (tunnel == null) {
            return R.err("方案对应的运行隧道不存在");
        }

        List<Forward> forwards = forwardService.list(
                new QueryWrapper<Forward>().eq("tunnel_id", group.getTunnelId()).orderByAsc("id")
        );
        List<ForwardRuntimeContext> restored = new ArrayList<>();
        for (Forward forward : forwards) {
            ForwardRuntimeContext context = buildRuntimeContext(forward, tunnel);
            R createResult = restoreRuntime(context, tunnel);
            if (createResult.getCode() != 0) {
                List<ForwardRuntimeContext> cleanupTargets = new ArrayList<>(restored);
                cleanupTargets.add(context);
                String cleanupError = deleteRuntimes(cleanupTargets, tunnel);
                return R.err("恢复转发「" + forward.getName() + "」失败：" + createResult.getMsg()
                        + appendCleanupMessage(cleanupError));
            }
            restored.add(context);
        }

        long now = System.currentTimeMillis();
        boolean tunnelUpdated = tunnelService.update(new UpdateWrapper<Tunnel>()
                .eq("id", group.getTunnelId())
                .set("status", 1)
                .set("updated_time", now));
        boolean groupUpdated = groupMapper.update(null, new UpdateWrapper<MultiTunnelGroup>()
                .eq("id", id)
                .set("status", PUBLISHED_STATUS)
                .set("updated_time", now)) > 0;
        if (!tunnelUpdated || !groupUpdated) {
            tunnelService.update(new UpdateWrapper<Tunnel>()
                    .eq("id", group.getTunnelId()).set("status", 0).set("updated_time", now));
            groupMapper.update(null, new UpdateWrapper<MultiTunnelGroup>()
                    .eq("id", id).set("status", STOPPED_STATUS).set("updated_time", now));
            String cleanupError = deleteRuntimes(restored, tunnel);
            return R.err("保存恢复状态失败" + appendCleanupMessage(cleanupError));
        }
        return R.ok("方案已恢复，现有转发已按新入口/出口重新下发，编号和端口保持不变");
    }

    private ForwardRuntimeContext buildRuntimeContext(Forward forward, Tunnel tunnel) {
        UserTunnel userTunnel = userTunnelService.getOne(new QueryWrapper<UserTunnel>()
                .eq("user_id", forward.getUserId())
                .eq("tunnel_id", tunnel.getId())
                .last("LIMIT 1"));
        Integer limiter = userTunnel == null ? null : userTunnel.getSpeedId();
        return new ForwardRuntimeContext(forward, userTunnel, limiter);
    }

    private R restoreRuntime(ForwardRuntimeContext context, Tunnel tunnel) {
        R createResult = multiForwardRuntimeService.createRuntime(
                context.forward, tunnel, context.limiter, context.userTunnel
        );
        if (createResult.getCode() != 0) {
            return createResult;
        }
        if (!Integer.valueOf(1).equals(context.forward.getStatus())) {
            return multiForwardRuntimeService.pauseRuntime(context.forward, tunnel, context.userTunnel);
        }
        return R.ok();
    }

    private String restoreRuntimes(List<ForwardRuntimeContext> contexts, Tunnel tunnel) {
        List<String> errors = new ArrayList<>();
        for (ForwardRuntimeContext context : contexts) {
            R result = restoreRuntime(context, tunnel);
            if (result.getCode() != 0) {
                errors.add(context.forward.getName() + "：" + result.getMsg());
            }
        }
        return String.join("；", errors);
    }

    private String deleteRuntimes(List<ForwardRuntimeContext> contexts, Tunnel tunnel) {
        List<String> errors = new ArrayList<>();
        for (ForwardRuntimeContext context : contexts) {
            R result = multiForwardRuntimeService.deleteRuntime(context.forward, tunnel, context.userTunnel);
            if (result.getCode() != 0) {
                errors.add(context.forward.getName() + "：" + result.getMsg());
            }
        }
        return String.join("；", errors);
    }

    private String appendRollbackMessage(String error, String successMessage) {
        return error == null || error.isBlank() ? "；" + successMessage : "；自动恢复失败：" + error;
    }

    private String appendCleanupMessage(String error) {
        return error == null || error.isBlank() ? "；方案仍保持停止状态" : "；清理失败：" + error;
    }

    private String validateExistingForwardPorts(Long tunnelId, List<Long> entryNodeIds, List<Long> exitNodeIds) {
        List<Forward> forwards = forwardService.list(new QueryWrapper<Forward>().eq("tunnel_id", tunnelId));
        if (forwards.isEmpty()) {
            return null;
        }
        Set<Long> nodeIds = new LinkedHashSet<>();
        nodeIds.addAll(entryNodeIds);
        nodeIds.addAll(exitNodeIds);
        Map<Long, Node> nodesById = nodeService.listByIds(nodeIds).stream()
                .collect(Collectors.toMap(Node::getId, Function.identity()));
        for (Long nodeId : nodeIds) {
            Node node = nodesById.get(nodeId);
            if (node == null) {
                return "所选节点不存在，请刷新后重试";
            }
            for (Forward forward : forwards) {
                Integer port = forward.getOutPort();
                if (port == null || node.getPortSta() == null || node.getPortEnd() == null
                        || port < node.getPortSta() || port > node.getPortEnd()) {
                    return "节点「" + node.getName() + "」的端口范围不包含现有中继端口 " + port;
                }
            }
        }
        return null;
    }

    private static final class ForwardRuntimeContext {
        private final Forward forward;
        private final UserTunnel userTunnel;
        private final Integer limiter;

        private ForwardRuntimeContext(Forward forward, UserTunnel userTunnel, Integer limiter) {
            this.forward = forward;
            this.userTunnel = userTunnel;
            this.limiter = limiter;
        }
    }

    private MultiTunnelGroup buildGroup(MultiTunnelGroupDto dto, long now) {
        MultiTunnelGroup group = new MultiTunnelGroup();
        group.setName(dto.getName().trim());
        group.setStrategy(dto.getStrategy());
        group.setProtocol(dto.getProtocol());
        group.setFlow(dto.getFlow());
        group.setTrafficRatio(dto.getTrafficRatio());
        group.setTcpListenAddr(dto.getTcpListenAddr().trim());
        group.setUdpListenAddr(dto.getUdpListenAddr().trim());
        group.setGatewayNodeId(dto.getGatewayNodeId());
        group.setDirectEntryPool(Boolean.TRUE.equals(dto.getDirectEntryPool()));
        group.setUpdatedTime(now);
        return group;
    }

    private void insertEndpoints(Long groupId, MultiTunnelGroupDto dto, long now) {
        insertEndpointList(groupId, new ArrayList<>(new LinkedHashSet<>(dto.getEntryNodeIds())), ROLE_ENTRY, now);
        insertEndpointList(groupId, new ArrayList<>(new LinkedHashSet<>(dto.getExitNodeIds())), ROLE_EXIT, now);
    }

    private void replaceEndpoints(Long groupId, MultiTunnelGroupDto dto, long now) {
        endpointMapper.delete(new QueryWrapper<MultiTunnelEndpoint>().eq("group_id", groupId));
        insertEndpoints(groupId, dto, now);
    }

    private String validatePublishedChanges(MultiTunnelGroup existing, MultiTunnelGroupDto dto) {
        boolean unchanged = Objects.equals(existing.getName(), dto.getName().trim())
                && Objects.equals(existing.getGatewayNodeId(), dto.getGatewayNodeId())
                && Objects.equals(Boolean.TRUE.equals(existing.getDirectEntryPool()), Boolean.TRUE.equals(dto.getDirectEntryPool()))
                && Objects.equals(existing.getProtocol(), dto.getProtocol())
                && Objects.equals(existing.getFlow(), dto.getFlow())
                && existing.getTrafficRatio().compareTo(dto.getTrafficRatio()) == 0
                && Objects.equals(existing.getTcpListenAddr(), dto.getTcpListenAddr().trim())
                && Objects.equals(existing.getUdpListenAddr(), dto.getUdpListenAddr().trim());
        return unchanged ? null : "运行中的方案只能调整入口节点和出口节点";
    }

    private void insertEndpointList(Long groupId, List<Long> nodeIds, String role, long now) {
        for (int index = 0; index < nodeIds.size(); index++) {
            MultiTunnelEndpoint endpoint = new MultiTunnelEndpoint();
            endpoint.setGroupId(groupId);
            endpoint.setNodeId(nodeIds.get(index));
            endpoint.setRole(role);
            endpoint.setPriority(index + 1);
            endpoint.setWeight(100);
            endpoint.setStatus(ENDPOINT_ENABLED);
            endpoint.setCreatedTime(now);
            endpoint.setUpdatedTime(now);
            endpointMapper.insert(endpoint);
        }
    }

    private String validateDto(MultiTunnelGroupDto dto, Long excludeId) {
        if (!ALLOWED_STRATEGIES.contains(dto.getStrategy())) {
            return "不支持的出口策略";
        }
        if (!ALLOWED_PROTOCOLS.contains(dto.getProtocol())) {
            return "不支持的协议类型";
        }
        if (dto.getFlow() == null || (dto.getFlow() != 1 && dto.getFlow() != 2)) {
            return "流量计算类型无效";
        }

        QueryWrapper<MultiTunnelGroup> nameQuery = new QueryWrapper<MultiTunnelGroup>()
                .eq("name", dto.getName().trim());
        if (excludeId != null) {
            nameQuery.ne("id", excludeId);
        }
        if (groupMapper.selectCount(nameQuery) > 0) {
            return "方案名称已存在";
        }

        Set<Long> entryIds = new LinkedHashSet<>(dto.getEntryNodeIds());
        Set<Long> exitIds = new LinkedHashSet<>(dto.getExitNodeIds());
        if (entryIds.isEmpty()) {
            return "至少选择一个入口节点";
        }
        if (exitIds.isEmpty()) {
            return "至少选择一个出口节点";
        }

        Set<Long> overlap = new HashSet<>(entryIds);
        overlap.retainAll(exitIds);
        if (!overlap.isEmpty()) {
            return "同一个节点不能同时作为入口和出口";
        }

        Set<Long> allNodeIds = new HashSet<>(entryIds);
        allNodeIds.addAll(exitIds);
        if (!Boolean.TRUE.equals(dto.getDirectEntryPool())) {
            if (dto.getGatewayNodeId() == null) {
                return "请选择统一接入节点，或开启直连入口池";
            }
            allNodeIds.add(dto.getGatewayNodeId());
        }
        List<Node> existingNodes = nodeService.listByIds(allNodeIds);
        if (existingNodes.size() != allNodeIds.size()) {
            return "部分节点不存在，请刷新节点列表后重试";
        }
        return null;
    }

    private Map<String, Object> buildGroupView(
            MultiTunnelGroup group,
            List<MultiTunnelEndpoint> endpoints,
            Map<Long, Node> nodesById
    ) {
        Map<String, Object> view = new LinkedHashMap<>();
        view.put("id", group.getId());
        view.put("name", group.getName());
        view.put("strategy", group.getStrategy());
        view.put("protocol", group.getProtocol());
        view.put("flow", group.getFlow());
        view.put("trafficRatio", group.getTrafficRatio());
        view.put("tcpListenAddr", group.getTcpListenAddr());
        view.put("udpListenAddr", group.getUdpListenAddr());
        view.put("gatewayNodeId", group.getGatewayNodeId());
        view.put("directEntryPool", Boolean.TRUE.equals(group.getDirectEntryPool()));
        view.put("tunnelId", group.getTunnelId());
        view.put("publishedTime", group.getPublishedTime());
        view.put("entryPoolToken", group.getEntryPoolToken());
        view.put("status", group.getStatus());
        view.put("createdTime", group.getCreatedTime());
        view.put("updatedTime", group.getUpdatedTime());
        Node gateway = group.getGatewayNodeId() == null ? null : nodesById.get(group.getGatewayNodeId());
        Map<String, Object> gatewayView = new LinkedHashMap<>();
        gatewayView.put("nodeId", group.getGatewayNodeId());
        gatewayView.put("nodeName", gateway != null ? gateway.getName() : "未选择");
        gatewayView.put("nodeIp", gateway != null ? resolveNodeAddress(gateway) : "-");
        gatewayView.put("connectedToCurrentPanel", gateway != null && WebSocketServer.isNodeConnected(group.getGatewayNodeId()));
        view.put("gateway", gatewayView);
        List<Map<String, Object>> entryViews = buildEndpointViews(endpoints, ROLE_ENTRY, nodesById);
        List<Map<String, Object>> exitViews = buildEndpointViews(endpoints, ROLE_EXIT, nodesById);
        view.put("entries", entryViews);
        view.put("exits", exitViews);
        boolean runtimeReady = (Boolean.TRUE.equals(group.getDirectEntryPool()) ||
                (gateway != null && WebSocketServer.isNodeConnected(group.getGatewayNodeId())))
                && entryViews.stream().allMatch(item -> Boolean.TRUE.equals(item.get("connectedToCurrentPanel")))
                && exitViews.stream().allMatch(item -> Boolean.TRUE.equals(item.get("connectedToCurrentPanel")));
        view.put("runtimeReady", runtimeReady);
        return view;
    }

    private List<Map<String, Object>> buildEndpointViews(
            List<MultiTunnelEndpoint> endpoints,
            String role,
            Map<Long, Node> nodesById
    ) {
        return endpoints.stream()
                .filter(endpoint -> role.equals(endpoint.getRole()))
                .map(endpoint -> {
                    Node node = nodesById.get(endpoint.getNodeId());
                    Map<String, Object> view = new LinkedHashMap<>();
                    view.put("id", endpoint.getId());
                    view.put("nodeId", endpoint.getNodeId());
                    view.put("nodeName", node != null ? node.getName() : "节点已删除");
                    view.put("nodeIp", node != null ? node.getIp() : "-");
                    view.put("nodeStatus", node != null ? node.getStatus() : 0);
                    view.put("connectedToCurrentPanel", WebSocketServer.isNodeConnected(endpoint.getNodeId()));
                    view.put("priority", endpoint.getPriority());
                    view.put("weight", endpoint.getWeight());
                    return view;
                })
                .collect(Collectors.toList());
    }

    private String resolveNodeAddress(Node node) {
        if (node.getIp() != null && !node.getIp().trim().isEmpty()) {
            return node.getIp().trim();
        }
        return node.getServerIp();
    }
}
