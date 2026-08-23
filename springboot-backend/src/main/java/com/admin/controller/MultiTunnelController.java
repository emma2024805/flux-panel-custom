package com.admin.controller;

import com.admin.common.annotation.RequireRole;
import com.admin.common.aop.LogAnnotation;
import com.admin.common.dto.MultiTunnelGroupDto;
import com.admin.common.lang.R;
import com.admin.service.MultiTunnelService;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.CrossOrigin;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.annotation.Resource;
import java.util.Map;

@RestController
@CrossOrigin
@RequestMapping("/api/v1/multi-tunnel")
public class MultiTunnelController {

    @Resource
    private MultiTunnelService multiTunnelService;

    @LogAnnotation
    @RequireRole
    @PostMapping("/list")
    public R list() {
        return multiTunnelService.listDrafts();
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/create")
    public R create(@Validated @RequestBody MultiTunnelGroupDto dto) {
        return multiTunnelService.createDraft(dto);
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/update")
    public R update(@Validated @RequestBody MultiTunnelGroupDto dto) {
        return multiTunnelService.updateDraft(dto);
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/delete")
    public R delete(@RequestBody Map<String, Object> params) {
        if (!params.containsKey("id")) {
            return R.err("草稿ID不能为空");
        }
        return multiTunnelService.deleteDraft(Long.valueOf(params.get("id").toString()));
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/validate")
    public R validate(@Validated @RequestBody MultiTunnelGroupDto dto) {
        return multiTunnelService.validateDraft(dto);
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/publish")
    public R publish(@RequestBody Map<String, Object> params) {
        if (!params.containsKey("id")) {
            return R.err("方案ID不能为空");
        }
        return multiTunnelService.publish(Long.valueOf(params.get("id").toString()));
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/stop")
    public R stop(@RequestBody Map<String, Object> params) {
        if (!params.containsKey("id")) {
            return R.err("方案ID不能为空");
        }
        return multiTunnelService.stopPublication(Long.valueOf(params.get("id").toString()));
    }

    @LogAnnotation
    @RequireRole
    @PostMapping("/resume")
    public R resume(@RequestBody Map<String, Object> params) {
        if (!params.containsKey("id")) {
            return R.err("方案ID不能为空");
        }
        return multiTunnelService.resumePublication(Long.valueOf(params.get("id").toString()));
    }
}
