package com.admin.service.impl;

import com.admin.common.lang.R;
import com.admin.entity.Forward;
import com.admin.entity.Node;
import com.admin.entity.Tunnel;
import com.admin.entity.UserTunnel;
import com.admin.service.DependencyCleanupService;
import com.admin.service.ForwardService;
import com.admin.service.NodeService;
import com.admin.service.TunnelService;
import com.admin.service.UserTunnelService;
import com.admin.service.UserService;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.annotation.Resource;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.LinkedHashSet;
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
    private UserService userService;

    @Override
    public R previewTunnel(Long id) {
        Tunnel tunnel = tunnelService.getById(id);
        if (tunnel == null) {
            return R.err("隧道不存在");
        }
        return R.ok(buildPreview("tunnel", id, tunnel.getName(), Collections.singletonList(id)));
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public R cleanupTunnel(Long id, String confirmName) {
        Tunnel tunnel = tunnelService.getById(id);
        if (tunnel == null) {
            return R.err("隧道不存在");
        }
        if (!tunnel.getName().equals(confirmName)) {
            return R.err("确认名称不匹配，请重新打开删除窗口");
        }

        List<Long> tunnelIds = Collections.singletonList(id);
        Map<String, Object> result = buildPreview("tunnel", id, tunnel.getName(), tunnelIds);
        removeTunnelDependencies(tunnelIds);
        if (!tunnelService.removeById(id)) {
            throw new IllegalStateException("隧道删除失败");
        }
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
        Map<String, Object> result = buildPreview("node", id, node.getName(), tunnelIds);
        result.put("tunnelNames", tunnels.stream().map(Tunnel::getName).collect(Collectors.toList()));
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
        Map<String, Object> result = buildPreview("node", id, node.getName(), tunnelIds);

        removeTunnelDependencies(tunnelIds);
        if (!tunnelIds.isEmpty()) {
            tunnelService.remove(new QueryWrapper<Tunnel>().in("id", tunnelIds));
        }
        if (!nodeService.removeById(id)) {
            throw new IllegalStateException("节点删除失败");
        }

        result.put("message", "节点及关联隧道、转发和用户权限已清理");
        return R.ok(result);
    }

    private Map<String, Object> buildPreview(
            String targetType,
            Long targetId,
            String targetName,
            List<Long> tunnelIds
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
        result.put("permissionUsers", findPermissionUsers(tunnelIds));
        result.put("hasDependencies", "node".equals(targetType)
                ? !tunnelIds.isEmpty()
                : forwardCount > 0 || permissionCount > 0);
        return result;
    }

    private List<Tunnel> findNodeTunnels(Long nodeId) {
        return tunnelService.list(new QueryWrapper<Tunnel>()
                .and(query -> query.eq("in_node_id", nodeId).or().eq("out_node_id", nodeId)));
    }

    private void removeTunnelDependencies(List<Long> tunnelIds) {
        if (tunnelIds.isEmpty()) {
            return;
        }
        forwardService.remove(new QueryWrapper<Forward>().in("tunnel_id", tunnelIds));
        userTunnelService.remove(new QueryWrapper<UserTunnel>().in("tunnel_id", tunnelIds));
    }

    private List<String> findPermissionUsers(List<Long> tunnelIds) {
        if (tunnelIds.isEmpty()) {
            return Collections.emptyList();
        }
        List<Integer> userIds = userTunnelService.list(
                new QueryWrapper<UserTunnel>().select("user_id").in("tunnel_id", tunnelIds)
        ).stream().map(UserTunnel::getUserId).filter(java.util.Objects::nonNull).collect(Collectors.toList());
        if (userIds.isEmpty()) {
            return Collections.emptyList();
        }
        Set<String> names = new LinkedHashSet<>();
        userService.list(new QueryWrapper<com.admin.entity.User>().in("id", userIds))
                .forEach(user -> {
                    if (user.getUser() != null && !user.getUser().trim().isEmpty()) {
                        names.add(user.getUser());
                    }
                });
        return new java.util.ArrayList<>(names);
    }
}
