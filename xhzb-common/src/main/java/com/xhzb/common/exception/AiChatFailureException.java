package com.xhzb.common.exception;

import com.xhzb.common.enums.AiChatFailure;

/** 携带受控的客服失败码，避免将上游异常和正文写入日志或响应。 */
public final class AiChatFailureException extends RuntimeException {
    private final AiChatFailure failure;

    public AiChatFailureException(AiChatFailure failure) {
        super(failure.name());
        this.failure = failure;
    }

    public AiChatFailure failure() {
        return failure;
    }
}
