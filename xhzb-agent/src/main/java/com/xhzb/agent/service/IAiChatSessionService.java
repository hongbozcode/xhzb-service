package com.xhzb.agent.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xhzb.agent.domain.AiChatRun;
import com.xhzb.agent.domain.dto.AiChatRequest;
import com.xhzb.agent.domain.vo.AiChatHistory;

import java.time.Duration;
import java.util.List;

/** Java 持久化会话和运行状态的服务。 */
public interface IAiChatSessionService {
    /** 在独立事务中受理请求，并取同一会话的授权历史。 */
    Claim claim(long userId, AiChatRequest request, Duration timeout);

    /** 查询当前用户可见的历史会话。 */
    List<AiChatHistory.Summary> list(long userId);

    /** 查询会话与指定或最新运行状态。 */
    AiChatHistory detail(long userId, String chatId, String runId);

    /** 隐藏会话并作废仍在进行的运行。 */
    void delete(long userId, String chatId);

    /** 下游消费事件前复核运行是否仍然有效。 */
    boolean active(AiChatRun run);

    /** 检查运行仍有效后原子保存最终结果并释放会话。 */
    AiChatHistory.Run finish(AiChatRun run, String status, String errorCode, String output,
                             String citations, String dependencies, String workflowState);

    /** Java 受理后的请求和有序模型输入。 */
    record Claim(AiChatRun run, String prompt, List<HistoryMessage> history,
                 ArrayNode historyDependencies, JsonNode previousState) { }

    /** 唯一会进入模型历史的字段。 */
    record HistoryMessage(String role, String content) { }
}
