SET @schema_name = DATABASE();

SET @has_direct_entry_pool = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @schema_name
    AND TABLE_NAME = 'multi_tunnel_group'
    AND COLUMN_NAME = 'direct_entry_pool'
);
SET @sql = IF(
  @has_direct_entry_pool = 0,
  'ALTER TABLE multi_tunnel_group ADD COLUMN direct_entry_pool TINYINT NOT NULL DEFAULT 0 AFTER gateway_node_id',
  'SELECT 1'
);
PREPARE statement FROM @sql;
EXECUTE statement;
DEALLOCATE PREPARE statement;

SET @has_entry_pool_token = (
  SELECT COUNT(*) FROM information_schema.COLUMNS
  WHERE TABLE_SCHEMA = @schema_name
    AND TABLE_NAME = 'multi_tunnel_group'
    AND COLUMN_NAME = 'entry_pool_token'
);
SET @sql = IF(
  @has_entry_pool_token = 0,
  'ALTER TABLE multi_tunnel_group ADD COLUMN entry_pool_token VARCHAR(64) DEFAULT NULL AFTER published_time',
  'SELECT 1'
);
PREPARE statement FROM @sql;
EXECUTE statement;
DEALLOCATE PREPARE statement;

SET @has_entry_pool_index = (
  SELECT COUNT(*) FROM information_schema.STATISTICS
  WHERE TABLE_SCHEMA = @schema_name
    AND TABLE_NAME = 'multi_tunnel_group'
    AND INDEX_NAME = 'uk_multi_tunnel_group_entry_pool_token'
);
SET @sql = IF(
  @has_entry_pool_index = 0,
  'ALTER TABLE multi_tunnel_group ADD UNIQUE KEY uk_multi_tunnel_group_entry_pool_token (entry_pool_token)',
  'SELECT 1'
);
PREPARE statement FROM @sql;
EXECUTE statement;
DEALLOCATE PREPARE statement;
