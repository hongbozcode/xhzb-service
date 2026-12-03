-- 在 20261130_ai_chat.sql 之后执行。旧回复的状态保持为空。
SET @add_workflow_state = IF(
    EXISTS(SELECT 1 FROM information_schema.columns
           WHERE table_schema = DATABASE() AND table_name = 'ai_chat_message' AND column_name = 'workflow_state_json'),
    'SELECT 1',
    'ALTER TABLE ai_chat_message ADD COLUMN workflow_state_json JSON NULL COMMENT ''客服工作流状态'''
);
PREPARE add_workflow_state FROM @add_workflow_state;
EXECUTE add_workflow_state;
DEALLOCATE PREPARE add_workflow_state;
