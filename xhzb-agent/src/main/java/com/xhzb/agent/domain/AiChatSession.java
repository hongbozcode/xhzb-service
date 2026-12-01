package com.xhzb.agent.domain;

import lombok.Data;

/** Java 持有的智询会话。 */
@Data
public class AiChatSession {
    /** 会话 ID。 */
    private String chatId;
    /** 会话所有者。 */
    private Long ownerUserId;
    /** 会话标题。 */
    private String title;
    /** 当前占用会话的运行。 */
    private String activeRunId;
    /** 最近一次受理的运行。 */
    private String latestRunId;
    /** 会话更新时间，Unix 毫秒。 */
    private Long updatedAt;
}
