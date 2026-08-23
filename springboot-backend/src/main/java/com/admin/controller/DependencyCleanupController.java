package com.admin.controller;

import com.admin.common.annotation.RequireRole;
import com.admin.common.aop.LogAnnotation;
import com.admin.common.lang.R;
import com.admin.service.DependencyCleanupService;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.Map;

@RestController
@CrossOrigin
@RequestMapping("/api/v1/cleanup")
public class DependencyCleanupController {

    @Resource
    private DependencyCleanupService dependencyCleanupService;

    @LogAnnotation
    @RequireRole
    @PostMapping("/tunnel/preview")
    public R previewTunnel(@RequestBody Map<String, Object> params) {
        Long id = getId(params);
        return id == null ? R.err("隧道ID不能为空") : dependencyCleanupService.previewTunnel(id);
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/tunnel/execute")
    public R cleanupTunnel(@RequestBody Map<String, Object> params) {
        Long id = getId(params);
        if (id == null) {
            return R.err("隧道ID不能为空");
        }
        return dependencyCleanupService.cleanupTunnel(id, getConfirmName(params));
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/node/preview")
    public R previewNode(@RequestBody Map<String, Object> params) {
        Long id = getId(params);
        return id == null ? R.err("节点ID不能为空") : dependencyCleanupService.previewNode(id);
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/node/execute")
    public R cleanupNode(@RequestBody Map<String, Object> params) {
        Long id = getId(params);
        if (id == null) {
            return R.err("节点ID不能为空");
        }
        return dependencyCleanupService.cleanupNode(id, getConfirmName(params));
    }

    private Long getId(Map<String, Object> params) {
        if (params == null || !params.containsKey("id") || params.get("id") == null) {
            return null;
        }
        return Long.valueOf(params.get("id").toString());
    }

    private String getConfirmName(Map<String, Object> params) {
        Object confirmName = params == null ? null : params.get("confirmName");
        return confirmName == null ? "" : confirmName.toString();
    }
}
