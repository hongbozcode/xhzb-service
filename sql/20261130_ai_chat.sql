-- A05/A06 增量迁移。以拥有现有智询页面权限的角色为默认授权范围。
CREATE TABLE IF NOT EXISTS `ai_chat_session` (
  `chat_id` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '会话标识',
  `owner_user_id` BIGINT NOT NULL COMMENT '会话所属用户',
  `title` VARCHAR(80) NOT NULL COMMENT '会话标题',
  `active_run_id` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT '单一活动运行',
  `latest_run_id` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT '最近一次运行',
  `created_at` BIGINT NOT NULL COMMENT '创建时间戳，毫秒',
  `updated_at` BIGINT NOT NULL COMMENT '更新时间戳，毫秒',
  `deleted_at` BIGINT DEFAULT NULL COMMENT '逻辑删除时间戳，毫秒',
  PRIMARY KEY (`chat_id`),
  KEY `ix_chat_owner_history` (`owner_user_id`, `deleted_at`, `updated_at`, `chat_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智询会话';

CREATE TABLE IF NOT EXISTS `ai_chat_run` (
  `run_id` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '一次推理运行',
  `chat_id` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '所属会话',
  `owner_user_id` BIGINT NOT NULL COMMENT '运行所属用户',
  `request_id` VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '调用方幂等键',
  `input_hash` CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '原请求规范化摘要',
  `trace_id` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '调用链标识',
  `status` VARCHAR(16) NOT NULL COMMENT 'running/completed/failed/cancelled',
  `error_code` VARCHAR(64) DEFAULT NULL COMMENT '受控失败码',
  `deadline_at` BIGINT NOT NULL COMMENT '运行失效时间戳，毫秒',
  `finished_at` BIGINT DEFAULT NULL COMMENT '结束时间戳，毫秒',
  PRIMARY KEY (`run_id`),
  UNIQUE KEY `uk_chat_run_request_owner` (`owner_user_id`, `request_id`),
  KEY `ix_chat_run_session` (`chat_id`, `run_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智询推理运行';

CREATE TABLE IF NOT EXISTS `ai_chat_message` (
  `message_id` BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '消息顺序',
  `chat_id` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '所属会话',
  `run_id` VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '所属运行',
  `role` VARCHAR(12) NOT NULL COMMENT 'user/assistant',
  `content` MEDIUMTEXT NOT NULL COMMENT '消息正文',
  `citations_json` JSON DEFAULT NULL COMMENT '实际绑定的引用',
  `dependencies_json` JSON DEFAULT NULL COMMENT '输出所依赖的知识或业务权限',
  PRIMARY KEY (`message_id`),
  UNIQUE KEY `uk_chat_message_run_role` (`run_id`, `role`),
  KEY `ix_chat_message_history` (`chat_id`, `message_id`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='智询消息';

INSERT INTO `sys_menu`
  (`menu_name`, `parent_id`, `order_num`, `path`, `menu_type`, `visible`, `status`, `perms`, `create_by`, `create_time`)
SELECT '智询对话', parent.menu_id, 1, '#', 'F', '0', '0', 'nursing:chat:use', 'admin', NOW()
FROM `sys_menu` parent
WHERE parent.component = 'nursing/zhixun/index'
  AND NOT EXISTS (SELECT 1 FROM `sys_menu` child WHERE child.perms = 'nursing:chat:use')
ORDER BY parent.menu_id
LIMIT 1;

INSERT IGNORE INTO `sys_role_menu` (`role_id`, `menu_id`)
SELECT member.role_id, child.menu_id
FROM `sys_menu` child
JOIN `sys_menu` parent ON parent.menu_id = child.parent_id AND parent.component = 'nursing/zhixun/index'
JOIN `sys_role_menu` member ON member.menu_id = parent.menu_id
WHERE child.perms = 'nursing:chat:use';
