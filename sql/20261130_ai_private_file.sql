CREATE TABLE IF NOT EXISTS `ai_private_file` (
  `id` varchar(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '私有文件ID',
  `purpose` varchar(24) NOT NULL COMMENT 'HEALTH_REPORT 或 KNOWLEDGE_SOURCE',
  `owner_user_id` bigint NOT NULL COMMENT '上传者ID',
  `object_key` varchar(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '私有存储对象键',
  `sha256` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '文件摘要',
  `byte_size` int unsigned NOT NULL COMMENT '文件字节数',
  `bound_id` bigint DEFAULT NULL COMMENT '该用途下所绑定的业务记录',
  `expires_at` datetime(3) NOT NULL COMMENT '未绑定文件的到期时间',
  `legacy_key_hash` char(64) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT '迁移来源标识摘要',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_ai_private_object` (`object_key`),
  UNIQUE KEY `uk_ai_private_legacy` (`purpose`, `bound_id`, `legacy_key_hash`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='AI私有文件登记';
