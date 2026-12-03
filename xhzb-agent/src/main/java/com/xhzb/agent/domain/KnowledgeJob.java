package com.xhzb.agent.domain;

import lombok.Data;

/** MySQL 持有的构建或清理任务。时间值统一使用 epoch 毫秒。 */
@Data
public class KnowledgeJob {
    /** 解析任务 ID。 */
    private String jobId;
    /** 所属知识记录。 */
    private Long knowledgeId;
    /** build 或 cleanup。 */
    private String jobType;
    /** 快照源版本。 */
    private Long sourceVersion;
    /** 首次提交任务的请求键。 */
    private String requestId;
    /** 已登记的向量流水线版本。 */
    private String pipelineVersion;
    /** 清理任务唯一目标。 */
    private String targetBuildId;
    /** 当前任务状态。 */
    private String status;
    /** 最近一次工作阶段。 */
    private String stage;
    /** 可公开的失败码。 */
    private String errorCode;
    /** 下一次领取时间。 */
    private Long availableAt;
    /** 当前尝试的租约到期时间。 */
    private Long leaseUntil;
    /** 当前尝试 ID。 */
    private String attemptId;
    /** 已发放的尝试数。 */
    private int attemptCount;
}
