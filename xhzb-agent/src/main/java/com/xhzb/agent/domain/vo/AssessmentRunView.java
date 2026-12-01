package com.xhzb.agent.domain.vo;

/** 当前操作者可查询的评估进度。 */
public record AssessmentRunView(
        /** 运行标识。 */ String runId,
        /** 评估记录标识，以字符串避免浏览器精度丢失。 */ String assessmentId,
        /** 当前运行状态。 */ String status,
        /** 受控错误码。 */ String errorCode,
        /** 可向操作者显示的错误提示。 */ String message) {
}
