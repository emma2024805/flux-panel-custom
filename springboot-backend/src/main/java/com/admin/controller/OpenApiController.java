package com.admin.controller;


import com.admin.common.aop.LogAnnotation;
import com.admin.common.lang.R;
import com.admin.common.utils.WebSocketServer;
import javax.servlet.http.HttpServletResponse;
import javax.servlet.http.HttpServletRequest;

import com.admin.common.utils.Md5Util;
import com.admin.entity.User;
import com.admin.entity.UserTunnel;
import com.admin.entity.Forward;
import com.admin.entity.MultiTunnelEndpoint;
import com.admin.entity.MultiTunnelGroup;
import com.admin.entity.Node;
import com.admin.mapper.MultiTunnelEndpointMapper;
import com.admin.mapper.MultiTunnelGroupMapper;
import com.alibaba.fastjson.JSONObject;
import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import org.springframework.web.bind.annotation.*;

import java.util.Objects;
import java.util.List;
import java.util.Map;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.stream.Collectors;
import javax.annotation.Resource;

@RestController
@CrossOrigin
@RequestMapping("/api/v1/open_api")
public class OpenApiController extends BaseController {

    @Resource
    private MultiTunnelGroupMapper multiTunnelGroupMapper;

    @Resource
    private MultiTunnelEndpointMapper multiTunnelEndpointMapper;

    @LogAnnotation
    @GetMapping("/sub_store")
    public Object create(
            @RequestParam("user") String user,
            @RequestParam("pwd") String pwd,
            @RequestParam(value = "tunnel", required = false, defaultValue = "-1") String tunnel,
            HttpServletResponse response) {
        JSONObject result = new JSONObject();
        result.put("upload", 0);
        result.put("download", 0);
        result.put("total", 0);
        result.put("expire", 0);
        // 校验 user 是否为空
        if (user == null || user.isEmpty()) {
            return R.err("用户不能为空");
        }
        if (pwd == null || pwd.isEmpty()) {
            return R.err("密码不能为空");
        }

        User userInfo = userService.getOne(new QueryWrapper<User>().eq("user", user));
        if (userInfo == null) {
            return R.err("鉴权失败");
        }

        String pwdMd5 = Md5Util.md5(pwd);
        if (!Objects.equals(pwdMd5, userInfo.getPwd())) {
            return R.err("鉴权失败");
        }

        final long GIGA = 1024L * 1024L * 1024L;
        String headerValue;

        if ("-1".equals(tunnel)) {
            headerValue = buildSubscriptionHeader(
                    userInfo.getOutFlow(),
                    userInfo.getInFlow(),
                    userInfo.getFlow() * GIGA,
                    userInfo.getExpTime() / 1000
            );
        } else {
            UserTunnel tunnelInfo = userTunnelService.getById(tunnel);
            if (tunnelInfo == null) return R.err("隧道不存在");
            if (!tunnelInfo.getUserId().toString().equals(userInfo.getId().toString())) return R.err("隧道不存在");
            headerValue = buildSubscriptionHeader(
                    tunnelInfo.getOutFlow(),
                    tunnelInfo.getInFlow(),
                    tunnelInfo.getFlow() * GIGA,
                    tunnelInfo.getExpTime() / 1000
            );
        }

        response.setHeader("subscription-userinfo", headerValue);
        return headerValue;
    }



    private String buildSubscriptionHeader(long upload, long download, long total, long expire) {
        return String.format("upload=%d; download=%d; total=%d; expire=%d", download, upload, total, expire);
    }

    @LogAnnotation
    @GetMapping("/entry_pool")
    public Object entryPool(
            @RequestParam("token") String token,
            @RequestParam("forward") Long forwardId,
            HttpServletRequest request
    ) {
        if (token == null || token.isBlank() || forwardId == null) {
            return R.err("入口池配置参数不完整");
        }
        MultiTunnelGroup group = multiTunnelGroupMapper.selectOne(
                new QueryWrapper<MultiTunnelGroup>().eq("entry_pool_token", token).last("LIMIT 1")
        );
        if (group == null || group.getTunnelId() == null || !Boolean.TRUE.equals(group.getDirectEntryPool())
                || !Objects.equals(group.getStatus(), 1)) {
            return R.err("入口池不存在或尚未发布");
        }
        Forward forward = forwardService.getById(forwardId);
        if (forward == null || !Objects.equals(Long.valueOf(forward.getTunnelId()), group.getTunnelId())) {
            return R.err("转发不存在或不属于该入口池");
        }

        List<MultiTunnelEndpoint> endpoints = multiTunnelEndpointMapper.selectList(
                new QueryWrapper<MultiTunnelEndpoint>()
                        .eq("group_id", group.getId())
                        .eq("role", "entry")
                        .eq("status", 1)
                        .orderByAsc("priority", "id")
        );
        List<Long> nodeIds = endpoints.stream().map(MultiTunnelEndpoint::getNodeId).distinct().collect(Collectors.toList());
        Map<Long, Node> nodes = nodeIds.isEmpty() ? Map.of() : nodeService.listByIds(nodeIds).stream()
                .collect(Collectors.toMap(Node::getId, node -> node));
        List<Map<String, Object>> entries = new ArrayList<>();
        for (MultiTunnelEndpoint endpoint : endpoints) {
            Node node = nodes.get(endpoint.getNodeId());
            if (node == null || !WebSocketServer.isNodeConnected(node.getId())) {
                continue;
            }
            String host = node.getIp() == null || node.getIp().isBlank() ? node.getServerIp() : node.getIp();
            if (host == null || host.isBlank() || forward.getOutPort() == null) {
                continue;
            }
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("id", node.getId());
            item.put("name", node.getName());
            item.put("host", host.trim());
            item.put("port", forward.getOutPort());
            item.put("weight", endpoint.getWeight() == null || endpoint.getWeight() <= 0 ? 1 : endpoint.getWeight());
            entries.add(item);
        }
        if (entries.isEmpty()) {
            return R.err("当前没有在线入口节点");
        }
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("version", 1);
        result.put("mode", "direct-entry-pool");
        result.put("name", group.getName());
        result.put("strategy", group.getStrategy() == null ? "round_robin" : group.getStrategy());
        result.put("protocol", group.getProtocol());
        result.put("refreshSeconds", 30);
        result.put("listenPort", forward.getInPort());
        result.put("forwardId", forward.getId());
        result.put("entries", entries);
        result.put("issuedAt", System.currentTimeMillis());
        result.put("source", request.getRequestURL().toString());
        return R.ok(result);
    }


}
