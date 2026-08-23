package com.admin.service.impl;

import com.admin.common.lang.R;
import com.admin.entity.Forward;
import com.admin.entity.MultiTunnelEndpoint;
import com.admin.entity.MultiTunnelGroup;
import com.admin.entity.Node;
import com.admin.entity.Tunnel;
import com.admin.entity.UserTunnel;
import com.admin.mapper.MultiTunnelEndpointMapper;
import com.admin.mapper.MultiTunnelGroupMapper;
import com.admin.service.DependencyCleanupService;
import com.admin.service.ForwardService;
import com.admin.service.NodeService;
import com.admin.service.TunnelService;
import com.admin.service.UserTunnelService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class DependencyCleanupServiceImpl implements DependencyCleanupService {

    @Resource
    private NodeService nodeService;

    @Resource
    private TunnelService tunnelService;

    @Resource
    private ForwardService forwardService;

    @Resource
    private UserTunnelService userTunnelService;

    @Resource
    private MultiTunnelEndpointMapper multiTunnelEndpointMapper;

    @Resource
    private MultiTunnelGroupMapper multiTunnelGroupMapper;

    @Override
    public R previewTunnel(Long id) {
        Tunnel tunnel = tunnelService.getById(id);
        if (tunnel == null) {
            return R.err("隧道不存在");
        }
        if (Integer.valueOf(3).equals(tunnel.getType())) {
            return R.err("多入口/多出口方案请在对应页面停止发布");
        }

        List<Long> tunnelIds = Collections.singletonList(id);
        return R.ok(buildPreview("tunnel", id, tunnel.getName(), tunnelIds, Collections.emptySet()));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R cleanupTunnel(Long id, String confirmName) {
        Tunnel tunnel = tunnelService.getById(id);
        if (tunnel == null) {
            return R.err("隧道不存在");
        }
        if (Integer.valueOf(3).equals(tunnel.getType())) {
            return R.err("多入口/多出口方案请在对应页面停止发布");
        }
        if (!tunnel.getName().equals(confirmName)) {
            return R.err("确认名称不匹配，请重新打开删除窗口");
        }

        List<Long> tunnelIds = Collections.singletonList(id);
        Map<String, Object> result = buildPreview("tunnel", id, tunnel.getName(), tunnelIds, Collections.emptySet());
        removeTunnelDependencies(tunnelIds);
        tunnelService.removeById(id);
        result.put("message", "隧道及关联转发、用户权限已清理");
        return R.ok(result);
    }

    @Override
    public R previewNode(Long id) {
        Node node = nodeService.getById(id);
        if (node == null) {
            return R.err("节点不存在");
        }

        List<Tunnel> tunnels = findNodeTunnels(id);
        List<Long> tunnelIds = tunnels.stream().map(Tunnel::getId).collect(Collectors.toList());
        Set<Long> groupIds = findMultiTunnelGroupIds(id);
        if (hasPublishedMultiTunnel(groupIds)) {
            return R.err("该节点正在被已发布的多入口/多出口方案使用，请先停止发布");
        }
        Map<String, Object> result = buildPreview("node", id, node.getName(), tunnelIds, groupIds);
        result.put("tunnelNames", tunnels.stream().map(Tunnel::getName).collect(Collectors.toList()));
        result.put("multiTunnelNames", findMultiTunnelNames(groupIds));
        return R.ok(result);
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R cleanupNode(Long id, String confirmName) {
        Node node = nodeService.getById(id);
        if (node == null) {
            return R.err("节点不存在");
        }
        if (!node.getName().equals(confirmName)) {
            return R.err("确认名称不匹配，请重新打开删除窗口");
        }

        List<Tunnel> tunnels = findNodeTunnels(id);
        List<Long> tunnelIds = tunnels.stream().map(Tunnel::getId).collect(Collectors.toList());
        Set<Long> groupIds = findMultiTunnelGroupIds(id);
        Map<String, Object> result = buildPreview("node", id, node.getName(), tunnelIds, groupIds);

        removeTunnelDependencies(tunnelIds);
        if (!tunnelIds.isEmpty()) {
            tunnelService.remove(new QueryWrapper<Tunnel>().in("id", tunnelIds));
        }
        removeMultiTunnelGroups(groupIds);
        nodeService.removeById(id);

        result.put("message", "节点及关联隧道、转发、用户权限和草稿已清理");
        return R.ok(result);
    }

    private Map<String, Object> buildPreview(
            String targetType,
            Long targetId,
            String targetName,
            List<Long> tunnelIds,
            Set<Long> groupIds
    ) {
        long forwardCount = tunnelIds.isEmpty() ? 0 : forwardService.count(
                new QueryWrapper<Forward>().in("tunnel_id", tunnelIds)
        );
        long permissionCount = tunnelIds.isEmpty() ? 0 : userTunnelService.count(
                new QueryWrapper<UserTunnel>().in("tunnel_id", tunnelIds)
        );

        Map<String, Object> result = new LinkedHashMap<>();
        result.put("targetType", targetType);
        result.put("targetId", targetId);
        result.put("targetName", targetName);
        result.put("tunnelCount", tunnelIds.size());
        result.put("forwardCount", forwardCount);
        result.put("permissionCount", permissionCount);
        result.put("multiTunnelCount", groupIds.size());
        boolean hasDependencies = "node".equals(targetType)
                ? !tunnelIds.isEmpty() || !groupIds.isEmpty()
                : forwardCount > 0 || permissionCount > 0;
        result.put("hasDependencies", hasDependencies);
        return result;
    }

    private List<Tunnel> findNodeTunnels(Long nodeId) {
        return tunnelService.list(new QueryWrapper<Tunnel>()
                .and(query -> query.eq("in_node_id", nodeId).or().eq("out_node_id", nodeId)));
    }

    private Set<Long> findMultiTunnelGroupIds(Long nodeId) {
        Set<Long> groupIds = multiTunnelEndpointMapper.selectList(
                        new QueryWrapper<MultiTunnelEndpoint>().eq("node_id", nodeId)
                ).stream()
                .map(MultiTunnelEndpoint::getGroupId)
                .collect(Collectors.toCollection(LinkedHashSet::new));
        multiTunnelGroupMapper.selectList(
                        new QueryWrapper<MultiTunnelGroup>().eq("gateway_node_id", nodeId)
                ).stream()
                .map(MultiTunnelGroup::getId)
                .forEach(groupIds::add);
        return groupIds;
    }

    private boolean hasPublishedMultiTunnel(Set<Long> groupIds) {
        if (groupIds.isEmpty()) {
            return false;
        }
        return multiTunnelGroupMapper.selectCount(
                new QueryWrapper<MultiTunnelGroup>()
                        .in("id", groupIds)
                        .eq("status", 1)
        ) > 0;
    }

    private List<String> findMultiTunnelNames(Set<Long> groupIds) {
        if (groupIds.isEmpty()) {
            return Collections.emptyList();
        }
        return multiTunnelGroupMapper.selectBatchIds(groupIds).stream()
                .map(MultiTunnelGroup::getName)
                .collect(Collectors.toList());
    }

    private void removeTunnelDependencies(List<Long> tunnelIds) {
        if (tunnelIds.isEmpty()) {
            return;
        }
        forwardService.remove(new QueryWrapper<Forward>().in("tunnel_id", tunnelIds));
        userTunnelService.remove(new QueryWrapper<UserTunnel>().in("tunnel_id", tunnelIds));
    }

    private void removeMultiTunnelGroups(Set<Long> groupIds) {
        if (groupIds.isEmpty()) {
            return;
        }
        multiTunnelEndpointMapper.delete(new QueryWrapper<MultiTunnelEndpoint>().in("group_id", groupIds));
        multiTunnelGroupMapper.delete(new QueryWrapper<MultiTunnelGroup>().in("id", groupIds));
    }
}
