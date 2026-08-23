CREATE TABLE IF NOT EXISTS `multi_tunnel_group` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `name` varchar(100) NOT NULL,
  `strategy` varchar(32) NOT NULL DEFAULT 'failover',
  `protocol` varchar(10) NOT NULL DEFAULT 'tls',
  `flow` int NOT NULL DEFAULT 2,
  `traffic_ratio` decimal(10,1) NOT NULL DEFAULT 1.0,
  `tcp_listen_addr` varchar(100) NOT NULL DEFAULT '[::]',
  `udp_listen_addr` varchar(100) NOT NULL DEFAULT '[::]',
  `gateway_node_id` bigint DEFAULT NULL,
  `tunnel_id` bigint DEFAULT NULL,
  `published_time` bigint DEFAULT NULL,
  `created_time` bigint NOT NULL,
  `updated_time` bigint NOT NULL,
  `status` int NOT NULL DEFAULT 0,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_multi_tunnel_group_name` (`name`),
  UNIQUE KEY `uk_multi_tunnel_group_tunnel` (`tunnel_id`),
  KEY `idx_multi_tunnel_group_gateway` (`gateway_node_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE TABLE IF NOT EXISTS `multi_tunnel_endpoint` (
  `id` bigint NOT NULL AUTO_INCREMENT,
  `group_id` bigint NOT NULL,
  `node_id` bigint NOT NULL,
  `role` varchar(16) NOT NULL,
  `priority` int NOT NULL DEFAULT 1,
  `weight` int NOT NULL DEFAULT 100,
  `created_time` bigint NOT NULL,
  `updated_time` bigint NOT NULL,
  `status` int NOT NULL DEFAULT 1,
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_multi_tunnel_endpoint` (`group_id`, `node_id`, `role`),
  KEY `idx_multi_tunnel_endpoint_group` (`group_id`),
  KEY `idx_multi_tunnel_endpoint_node` (`node_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;
