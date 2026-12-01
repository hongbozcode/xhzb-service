package com.xhzb.agent.domain.vo;

import com.fasterxml.jackson.databind.JsonNode;
import lombok.AllArgsConstructor;
import lombok.Data;

import java.util.List;

/** 当前操作者可读取的会话详情。 */
@Data
@AllArgsConstructor
public class AiChatHistory {
    /** 会话 ID。 */
    private String chatId;
    /** 会话标题。 */
    private String title;
    /** 会话更新时间，Unix 毫秒。 */
    private long updatedAt;
    /** 有序的可见消息。 */
    private List<Message> messages;
    /** 指定运行或最近运行的状态。 */
    private Run run;

    /** 历史列表的一项。 */
    @Data
    public static class Summary {
        /** 会话 ID。 */
        private String chatId;
        /** 会话标题。 */
        private String title;
        /** 更新时间，Unix 毫秒。 */
        private long updatedAt;
        /** 最近一次运行的状态。 */
        private String runStatus;
    }

    /** 历史页面可显示的消息。 */
    @Data
    @AllArgsConstructor
    public static class Message {
        /** 字符串消息 ID。 */
        private String messageId;
        /** 运行 ID。 */
        private String runId;
        /** 对话角色。 */
        private String role;
        /** 已通过权限判断的内容或受控占位。 */
        private String content;
        /** 当前可展示的引用，纯聊天为空。 */
        private List<JsonNode> citations;
    }

    /** 断线后可查询的运行状态。 */
    @Data
    @AllArgsConstructor
    public static class Run {
        /** 运行 ID。 */
        private String runId;
        /** 客户端幂等键。 */
        private String requestId;
        /** 持久化运行状态。 */
        private String status;
        /** 失败时的受控错误码。 */
        private String errorCode;
    }
}
