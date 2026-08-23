package com.admin.service;

import com.admin.common.lang.R;
import com.admin.entity.Forward;
import com.admin.entity.Tunnel;
import com.admin.entity.UserTunnel;

import java.util.List;

public interface MultiForwardRuntimeService {

    int MULTI_TUNNEL_TYPE = 3;

    Integer allocateRelayPort(Long tunnelId, Long excludeForwardId);

    R createRuntime(Forward forward, Tunnel tunnel, Integer limiter, UserTunnel userTunnel);

    R deleteRuntime(Forward forward, Tunnel tunnel, UserTunnel userTunnel);

    R pauseRuntime(Forward forward, Tunnel tunnel, UserTunnel userTunnel);

    R resumeRuntime(Forward forward, Tunnel tunnel, UserTunnel userTunnel);

    R updateRuntimeTopology(Long tunnelId, List<Long> entryNodeIds, List<Long> exitNodeIds);

    R updateRuntimeTarget(Forward originalForward, Forward updatedForward, Tunnel tunnel, UserTunnel userTunnel);

    R migrateRuntimeScheme(
            Forward originalForward,
            Forward updatedForward,
            Tunnel originalTunnel,
            Tunnel targetTunnel,
            Integer originalLimiter,
            Integer targetLimiter,
            UserTunnel originalUserTunnel,
            UserTunnel targetUserTunnel
    );

    R diagnoseRuntime(Forward forward, Tunnel tunnel);
}
