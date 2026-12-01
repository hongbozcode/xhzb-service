-- 先检查重复并人工核对关联的入住记录。保留已有报告，禁止自动去重。
SELECT health_assessment_id, COUNT(*) AS report_count
FROM health_assessment_report WHERE health_assessment_id IS NOT NULL
GROUP BY health_assessment_id HAVING COUNT(*) > 1;

SET @assessment_ddl = IF(EXISTS (
  SELECT 1 FROM information_schema.statistics WHERE table_schema = DATABASE()
    AND table_name = 'health_assessment_report' AND index_name = 'uk_health_assessment_report'
), 'SELECT 1',
   'ALTER TABLE health_assessment_report ADD UNIQUE KEY uk_health_assessment_report (health_assessment_id)');
PREPARE assessment_ddl FROM @assessment_ddl;
EXECUTE assessment_ddl;
DEALLOCATE PREPARE assessment_ddl;

SET @assessment_ddl = IF(EXISTS (
  SELECT 1 FROM information_schema.columns WHERE table_schema = DATABASE()
    AND table_name = 'health_assessment' AND column_name = 'input_revision'
), 'SELECT 1',
   'ALTER TABLE health_assessment ADD COLUMN input_revision BIGINT NOT NULL DEFAULT 0 COMMENT ''评估输入版本'', ADD COLUMN active_run_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT ''活动评估运行'', ADD COLUMN private_report_file_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin DEFAULT NULL COMMENT ''当前私有体检报告''');
PREPARE assessment_ddl FROM @assessment_ddl;
EXECUTE assessment_ddl;
DEALLOCATE PREPARE assessment_ddl;

CREATE TABLE IF NOT EXISTS `ai_assessment_run` (
  `run_id` varchar(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '评估运行ID',
  `assessment_id` bigint NOT NULL COMMENT '评估记录ID',
  `actor_user_id` bigint NOT NULL COMMENT '提交人ID',
  `request_id` varchar(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '该用户的请求键',
  `input_revision` bigint NOT NULL COMMENT '使用的输入版本',
  `input_hash` char(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '提交表单摘要',
  `trace_id` varchar(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL COMMENT '跨服务跟踪标识',
  `status` varchar(16) NOT NULL COMMENT 'running/completed/failed/cancelled',
  `error_code` varchar(64) DEFAULT NULL COMMENT '受控错误码',
  `deadline_at` bigint NOT NULL COMMENT '总截止时间戳，毫秒',
  `finished_at` bigint DEFAULT NULL COMMENT '结束时间戳，毫秒',
  `prompt_version` varchar(40) NOT NULL COMMENT '提示词版本',
  `result_version` int NOT NULL COMMENT '结构化结果版本',
  PRIMARY KEY (`run_id`),
  UNIQUE KEY `uk_assessment_actor_request` (`actor_user_id`, `request_id`),
  KEY `ix_assessment_version_status` (`assessment_id`, `input_revision`, `status`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci COMMENT='健康评估运行';
