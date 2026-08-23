package com.admin.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.EqualsAndHashCode;

@Data
@EqualsAndHashCode(callSuper = true)
@TableName("multi_tunnel_endpoint")
public class MultiTunnelEndpoint extends BaseEntity {

    private static final long serialVersionUID = 1L;

    private Long groupId;
    private Long nodeId;
    private String role;
    private Integer priority;
    private Integer weight;
}
