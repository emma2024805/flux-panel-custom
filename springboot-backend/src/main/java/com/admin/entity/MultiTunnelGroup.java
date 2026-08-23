package com.admin.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

import java.math.BigDecimal;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("multi_tunnel_group")
public class MultiTunnelGroup extends BaseEntity {

    private static final long serialVersionUID = 1L;

    private String name;
    private String strategy;
    private String protocol;
    private Integer flow;
    private BigDecimal trafficRatio;
    private String tcpListenAddr;
    private String udpListenAddr;
    private Long gatewayNodeId;
    private Long tunnelId;
    private Long publishedTime;
    /** Token used by direct-entry clients to fetch configuration. */
    private String entryPoolToken;
    private Boolean directEntryPool;
}
