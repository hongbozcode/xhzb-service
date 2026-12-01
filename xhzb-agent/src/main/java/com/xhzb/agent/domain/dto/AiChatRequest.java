package com.xhzb.agent.domain.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Data;

/** 管理端提交的智询输入。 */
@Data
public class AiChatRequest {
    public static final String WIRE_ID = "^[A-Za-z0-9][A-Za-z0-9_-]{0,127}$";

    /** 用户发起本轮请求时生成的幂等键。 */
    @NotBlank
    @Pattern(regexp = WIRE_ID)
    private String requestId;

    /** 省略时由服务端创建会话。 */
    @Pattern(regexp = WIRE_ID)
    private String chatId;

    /** 用户原始问题。 */
    @NotBlank
    @Size(max = 12000)
    private String prompt;
}
