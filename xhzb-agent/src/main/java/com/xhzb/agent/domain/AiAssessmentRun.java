package com.xhzb.agent.domain;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import lombok.Data;

/** 本次评估运行及其终态。 */
@Data
public class AiAssessmentRun {
    /** 运行标识。 */
    @TableId(type = IdType.INPUT)
    private String runId;
    /** 评估记录。 */
    private Long assessmentId;
    /** 发起请求的用户。 */
    private Long actorUserId;
    /** 客户端幂等键。 */
    private String requestId;
    /** 本次输入版本。 */
    private Long inputRevision;
    /** 规范化表单摘要。 */
    private String inputHash;
    /** 模型链路追踪标识。 */
    private String traceId;
    /** 本次运行状态。 */
    private String status;
    /** 受控失败码。 */
    private String errorCode;
    /** 总截止时间戳，毫秒。 */
    private Long deadlineAt;
    /** 结束时间戳，毫秒。 */
    private Long finishedAt;
    /** 提示词版本。 */
    private String promptVersion;
    /** 输出契约版本。 */
    private Integer resultVersion;
}
