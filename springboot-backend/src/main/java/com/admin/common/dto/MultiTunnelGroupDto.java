package com.admin.common.dto;

import lombok.Data;

import javax.validation.constraints.DecimalMax;
import javax.validation.constraints.DecimalMin;
import javax.validation.constraints.NotBlank;
import javax.validation.constraints.NotEmpty;
import javax.validation.constraints.NotNull;
import javax.validation.constraints.Size;
import java.math.BigDecimal;
import java.util.List;

@Data
public class MultiTunnelGroupDto {

    private Long id;

    private Long gatewayNodeId;

    /** When true, the domain only returns configuration and every entry listens directly. */
    private Boolean directEntryPool = false;

    @NotBlank(message = "方案名称不能为空")
    private String name;

    @NotBlank(message = "出口策略不能为空")
    private String strategy;

    @NotBlank(message = "协议类型不能为空")
    private String protocol;

    @NotNull(message = "流量计算类型不能为空")
    private Integer flow;

    @NotNull(message = "流量倍率不能为空")
    @DecimalMin(value = "0.1", message = "流量倍率不能小于0.1")
    @DecimalMax(value = "100.0", message = "流量倍率不能大于100")
    private BigDecimal trafficRatio;

    @NotBlank(message = "TCP监听地址不能为空")
    private String tcpListenAddr;

    @NotBlank(message = "UDP监听地址不能为空")
    private String udpListenAddr;

    @NotEmpty(message = "至少选择一个入口节点")
    @Size(max = 10, message = "入口节点最多选择10个")
    private List<Long> entryNodeIds;

    @NotEmpty(message = "至少选择一个出口节点")
    @Size(max = 10, message = "出口节点最多选择10个")
    private List<Long> exitNodeIds;
}
