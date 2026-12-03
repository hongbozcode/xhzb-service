package com.xhzb.agent.domain;

import lombok.Data;

/** 单次尝试有独立构建 ID 与不可续期的总截止时间。 */
@Data
public class KnowledgeAttempt {
    /** 尝试 ID。 */
    private String attemptId;
    /** 所属任务 ID。 */
    private String jobId;
    /** 写入或清理的构建 ID。 */
    private String buildId;
    /** 领取者标识。 */
    private String workerId;
    /** 尝试状态。 */
    private String status;
    /** 最大执行截止时间。 */
    private Long hardDeadline;
    /** 已核验清单摘要。 */
    private String manifestSha256;
    /** 已核验切片数。 */
    private Integer chunkCount;
}
