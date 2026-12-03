package com.xhzb.common.enums;

/** 智询浏览器流允许暴露的失败信息。 */
public enum AiChatFailure {
    INVALID_ARGUMENT("上游拒绝了聊天请求", false),
    UPSTREAM_AUTH_FAILED("客服服务鉴权失败", false),
    UPSTREAM_REQUEST_REJECTED("模型服务拒绝了请求", false),
    UPSTREAM_INVALID_RESULT("模型结果不符合契约", false),
    UPSTREAM_INTERRUPTED("客服响应提前中断", true),
    UPSTREAM_PROTOCOL_ERROR("客服响应格式无效", false),
    UPSTREAM_UNAVAILABLE("客服服务暂不可用", true),
    CAPABILITY_UNAVAILABLE("客服能力当前不可用", false),
    CATALOG_ACCESS_DENIED("当前账号无权查询该护理目录，或登录已过期", false),
    CATALOG_UNAVAILABLE("护理目录暂不可用", true),
    KNOWLEDGE_UNAVAILABLE("本轮知识资料暂不可用或访问权限已变化", true),
    RATE_LIMITED("请求过多，请稍后重试", true),
    TIMEOUT("本轮回复超时", true),
    CHAT_DELETED("会话已删除", false),
    CLIENT_DISCONNECTED("浏览器已断开", false),
    CANCELLED("本轮回复已取消", false),
    INTERNAL("客服处理失败", false),
    PERSISTENCE_FAILED("本轮结果保存失败，请刷新历史确认", true);

    private final String message;
    private final boolean retryable;

    AiChatFailure(String message, boolean retryable) {
        this.message = message;
        this.retryable = retryable;
    }

    public String message() {
        return message;
    }

    public boolean retryable() {
        return retryable;
    }

    public static AiChatFailure fromCode(String code, AiChatFailure fallback) {
        if (code == null) {
            return fallback;
        }
        try {
            return valueOf(code);
        } catch (IllegalArgumentException invalidCode) {
            return fallback;
        }
    }

}
