package com.xhzb.agent.domain;

import lombok.Data;

/** Java 持有的一次智询推理运行。 */
@Data
public class AiChatRun {
    /** 运行 ID。 */
    private String runId;
    /** 会话 ID。 */
    private String chatId;
    /** 操作者 ID。 */
    private Long ownerUserId;
    /** 操作者提供的幂等键。 */
    private String requestId;
    /** 规范化请求摘要。 */
    private String inputHash;
    /** 跨服务跟踪号。 */
    private String traceId;
    /** 运行状态。 */
    private String status;
    /** 受控失败码。 */
    private String errorCode;
    /** 运行的绝对截止时间，Unix 毫秒。 */
    private Long deadlineAt;
}
