SET @schema_name = DATABASE();

SET @has_gateway_node_id = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @schema_name
    AND TABLE_NAME = 'multi_tunnel_group'
    AND COLUMN_NAME = 'gateway_node_id'
);
SET @sql = IF(
  @has_gateway_node_id = 0,
  'ALTER TABLE multi_tunnel_group ADD COLUMN gateway_node_id BIGINT DEFAULT NULL AFTER udp_listen_addr',
  'SELECT 1'
);
PREPARE statement FROM @sql;
EXECUTE statement;
DEALLOCATE PREPARE statement;

SET @has_tunnel_id = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @schema_name
    AND TABLE_NAME = 'multi_tunnel_group'
    AND COLUMN_NAME = 'tunnel_id'
);
SET @sql = IF(
  @has_tunnel_id = 0,
  'ALTER TABLE multi_tunnel_group ADD COLUMN tunnel_id BIGINT DEFAULT NULL AFTER gateway_node_id',
  'SELECT 1'
);
PREPARE statement FROM @sql;
EXECUTE statement;
DEALLOCATE PREPARE statement;

SET @has_published_time = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @schema_name
    AND TABLE_NAME = 'multi_tunnel_group'
    AND COLUMN_NAME = 'published_time'
);
SET @sql = IF(
  @has_published_time = 0,
  'ALTER TABLE multi_tunnel_group ADD COLUMN published_time BIGINT DEFAULT NULL AFTER tunnel_id',
  'SELECT 1'
);
PREPARE statement FROM @sql;
EXECUTE statement;
DEALLOCATE PREPARE statement;

SET @has_tunnel_index = (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = @schema_name
    AND TABLE_NAME = 'multi_tunnel_group'
    AND INDEX_NAME = 'uk_multi_tunnel_group_tunnel'
);
SET @sql = IF(
  @has_tunnel_index = 0,
  'ALTER TABLE multi_tunnel_group ADD UNIQUE KEY uk_multi_tunnel_group_tunnel (tunnel_id)',
  'SELECT 1'
);
PREPARE statement FROM @sql;
EXECUTE statement;
DEALLOCATE PREPARE statement;

SET @has_gateway_index = (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = @schema_name
    AND TABLE_NAME = 'multi_tunnel_group'
    AND INDEX_NAME = 'idx_multi_tunnel_group_gateway'
);
SET @sql = IF(
  @has_gateway_index = 0,
  'ALTER TABLE multi_tunnel_group ADD KEY idx_multi_tunnel_group_gateway (gateway_node_id)',
  'SELECT 1'
);
PREPARE statement FROM @sql;
EXECUTE statement;
DEALLOCATE PREPARE statement;
