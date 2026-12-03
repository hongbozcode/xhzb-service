package com.xhzb.agent.mapper;

import com.xhzb.agent.domain.AiChatMessage;
import com.xhzb.agent.domain.AiChatRun;
import com.xhzb.agent.domain.AiChatSession;
import com.xhzb.agent.domain.vo.AiChatHistory;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

/** 会话、运行和消息的数据库持久化。 */
@Mapper
public interface AiChatMapper {
    @Select("""
            SELECT s.chat_id AS chatId, s.title, s.updated_at AS updatedAt,
                   CASE WHEN r.status = 'running' AND r.deadline_at <= #{now} THEN 'failed'
                        ELSE r.status END AS runStatus
            FROM ai_chat_session s LEFT JOIN ai_chat_run r ON r.run_id = s.latest_run_id
            WHERE s.owner_user_id = #{owner} AND s.deleted_at IS NULL
            ORDER BY s.updated_at DESC, s.chat_id DESC
            """)
    List<AiChatHistory.Summary> list(@Param("owner") long owner, @Param("now") long now);

    String SESSION_COLUMNS = """
            chat_id AS chatId, owner_user_id AS ownerUserId, title,
            active_run_id AS activeRunId, latest_run_id AS latestRunId, updated_at AS updatedAt
            """;

    @Select("SELECT " + SESSION_COLUMNS + """
            FROM ai_chat_session WHERE chat_id = #{chatId} AND owner_user_id = #{owner} AND deleted_at IS NULL
            """)
    AiChatSession findSession(@Param("chatId") String chatId, @Param("owner") long owner);

    @Select("SELECT " + SESSION_COLUMNS + """
            FROM ai_chat_session WHERE chat_id = #{chatId} AND owner_user_id = #{owner} AND deleted_at IS NULL
            FOR UPDATE
            """)
    AiChatSession lockSession(@Param("chatId") String chatId, @Param("owner") long owner);

    @Insert("""
            INSERT INTO ai_chat_session(chat_id, owner_user_id, title, created_at, updated_at)
            VALUES(#{chatId}, #{ownerUserId}, #{title}, #{updatedAt}, #{updatedAt})
            """)
    void insertSession(AiChatSession session);

    @Update("""
            UPDATE ai_chat_session SET active_run_id = #{runId}, latest_run_id = #{runId}, updated_at = #{now}
            WHERE chat_id = #{chatId} AND owner_user_id = #{owner} AND deleted_at IS NULL AND active_run_id IS NULL
            """)
    int claimSlot(@Param("chatId") String chatId, @Param("owner") long owner,
                  @Param("runId") String runId, @Param("now") long now);

    @Update("""
            UPDATE ai_chat_session SET active_run_id = NULL, updated_at = #{now}
            WHERE chat_id = #{chatId} AND active_run_id = #{runId}
            """)
    int releaseSlot(@Param("chatId") String chatId, @Param("runId") String runId, @Param("now") long now);

    @Update("""
            UPDATE ai_chat_session SET active_run_id = NULL, deleted_at = #{now}, updated_at = #{now}
            WHERE chat_id = #{chatId} AND owner_user_id = #{owner} AND deleted_at IS NULL
            """)
    int deleteSession(@Param("chatId") String chatId, @Param("owner") long owner, @Param("now") long now);

    String RUN_COLUMNS = """
            run_id AS runId, chat_id AS chatId, owner_user_id AS ownerUserId, request_id AS requestId,
            input_hash AS inputHash, trace_id AS traceId, status, error_code AS errorCode, deadline_at AS deadlineAt
            """;

    @Select("SELECT " + RUN_COLUMNS + "FROM ai_chat_run WHERE owner_user_id = #{owner} AND request_id = #{requestId}")
    AiChatRun findRequest(@Param("owner") long owner, @Param("requestId") String requestId);

    @Select("SELECT " + RUN_COLUMNS + "FROM ai_chat_run WHERE run_id = #{runId}")
    AiChatRun findRun(@Param("runId") String runId);

    @Select("SELECT " + RUN_COLUMNS + "FROM ai_chat_run WHERE run_id = #{runId} FOR UPDATE")
    AiChatRun lockRun(@Param("runId") String runId);

    @Insert("""
            INSERT INTO ai_chat_run (run_id, chat_id, owner_user_id, request_id, input_hash, trace_id, status, deadline_at)
            VALUES (#{runId}, #{chatId}, #{ownerUserId}, #{requestId}, #{inputHash}, #{traceId}, #{status}, #{deadlineAt})
            """)
    void insertRun(AiChatRun run);

    @Update("""
            UPDATE ai_chat_run SET status = #{status}, error_code = #{code}, finished_at = #{now}
            WHERE run_id = #{runId} AND status = 'running'
            """)
    int finishRun(@Param("runId") String runId, @Param("status") String status,
                  @Param("code") String code, @Param("now") long now);

    @Select("""
            SELECT EXISTS(
                SELECT 1 FROM ai_chat_session s JOIN ai_chat_run r ON r.run_id = s.active_run_id
                WHERE s.chat_id = #{chatId} AND s.owner_user_id = #{owner} AND s.deleted_at IS NULL
                  AND r.run_id = #{runId} AND r.status = 'running' AND r.deadline_at > #{now}
            )
            """)
    boolean active(@Param("chatId") String chatId, @Param("owner") long owner,
                   @Param("runId") String runId, @Param("now") long now);

    @Insert("""
            INSERT INTO ai_chat_message(chat_id, run_id, role, content, citations_json, dependencies_json, workflow_state_json)
            VALUES (#{chatId}, #{runId}, #{role}, #{content}, #{citations}, #{dependencies}, #{workflowState})
            """)
    void insertMessage(@Param("chatId") String chatId, @Param("runId") String runId, @Param("role") String role,
                       @Param("content") String content, @Param("citations") String citations,
                       @Param("dependencies") String dependencies, @Param("workflowState") String workflowState);

    String MESSAGE_COLUMNS = """
            m.message_id AS messageId, m.run_id AS runId, m.role, m.content,
            m.citations_json AS citationsJson, m.dependencies_json AS dependenciesJson,
            m.workflow_state_json AS workflowStateJson
            """;

    @Select("SELECT " + MESSAGE_COLUMNS + """
            FROM ai_chat_message m WHERE m.chat_id = #{chatId} ORDER BY m.message_id
            """)
    List<AiChatMessage> history(@Param("chatId") String chatId);

    @Select("SELECT " + MESSAGE_COLUMNS + """
            FROM ai_chat_message m JOIN ai_chat_run r ON r.run_id = m.run_id
            WHERE m.chat_id = #{chatId} AND r.status = 'completed'
            ORDER BY m.message_id DESC LIMIT 32
            """)
    List<AiChatMessage> completedContext(@Param("chatId") String chatId);
}
