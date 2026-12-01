package com.xhzb.common.exception;

/** 传给智询控制器的受控错误以及幂等查回标识。 */
public class AiChatException extends RuntimeException {
    private final int httpStatus;
    private final String errorCode;
    private final String chatId;
    private final String runId;

    public AiChatException(int httpStatus, String errorCode, String message) {
        this(httpStatus, errorCode, message, null, null);
    }

    public AiChatException(int httpStatus, String errorCode, String message, String chatId, String runId) {
        super(message);
        this.httpStatus = httpStatus;
        this.errorCode = errorCode;
        this.chatId = chatId;
        this.runId = runId;
    }

    public int httpStatus() { return httpStatus; }
    public String errorCode() { return errorCode; }
    public String chatId() { return chatId; }
    public String runId() { return runId; }
}
