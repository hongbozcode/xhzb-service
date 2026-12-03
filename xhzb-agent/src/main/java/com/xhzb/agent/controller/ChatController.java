package com.xhzb.agent.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.xhzb.agent.domain.dto.AiChatRequest;
import com.xhzb.agent.service.IAiChatSessionService;
import com.xhzb.agent.service.impl.AiChatStreamService;
import com.xhzb.common.core.controller.BaseController;
import com.xhzb.common.core.domain.AjaxResult;
import com.xhzb.common.core.page.TableDataInfo;
import com.xhzb.common.exception.AiChatException;
import com.xhzb.framework.config.SecurityConfig;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

import java.util.Map;

/** 智询页面唯一的会话和 SSE 业务入口。 */
@RestController
@RequestMapping("/ai")
@RequiredArgsConstructor
public class ChatController extends BaseController {
    private final IAiChatSessionService sessions;
    private final AiChatStreamService streams;
    @Value("${token.header:Authorization}")
    private String userTokenHeader;

    /** 受理本轮问题并返回浏览器 SSE。 */
    @PreAuthorize("@ss.hasPermi('nursing:chat:use')")
    @PostMapping(value = "/chat", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<Flux<ServerSentEvent<JsonNode>>> chat(@Valid @RequestBody AiChatRequest request,
                                                               HttpServletRequest servletRequest) {
        String credential = servletRequest.getHeader(userTokenHeader);
        if (credential != null && credential.startsWith("Bearer ")) {
            credential = credential.substring(7);
        }
        Flux<ServerSentEvent<JsonNode>> stream = streams.start(getUserId(), request, credential);
        // 初始请求完成方法鉴权和会话受理后，允许 Servlet 派发该响应的完成结果。
        servletRequest.setAttribute(SecurityConfig.AUTHORIZED_ASYNC_DISPATCH,
                servletRequest.getMethod() + " " + servletRequest.getServletPath());
        return ResponseEntity.ok().contentType(MediaType.TEXT_EVENT_STREAM)
                .header(HttpHeaders.CACHE_CONTROL, "no-cache, no-transform")
                .header("X-Accel-Buffering", "no")
                .body(stream);
    }

    /** 分页读取当前用户的会话。 */
    @PreAuthorize("@ss.hasPermi('nursing:chat:use')")
    @GetMapping("/history")
    public TableDataInfo history() {
        startPage();
        return getDataTable(sessions.list(getUserId()));
    }

    /** 查询会话正文和最新或指定运行，供断线恢复。 */
    @PreAuthorize("@ss.hasPermi('nursing:chat:use')")
    @GetMapping("/history/{chatId}")
    public AjaxResult detail(@PathVariable @Pattern(regexp = AiChatRequest.WIRE_ID) String chatId,
                             @RequestParam(required = false) @Pattern(regexp = AiChatRequest.WIRE_ID) String runId) {
        return AjaxResult.success(sessions.detail(getUserId(), chatId, runId));
    }

    /** 隐藏当前用户自己的会话并作废活动运行。 */
    @PreAuthorize("@ss.hasPermi('nursing:chat:use')")
    @DeleteMapping("/history/{chatId}")
    public AjaxResult delete(@PathVariable @Pattern(regexp = AiChatRequest.WIRE_ID) String chatId) {
        sessions.delete(getUserId(), chatId);
        return AjaxResult.success();
    }

    @ExceptionHandler(AiChatException.class)
    public ResponseEntity<AjaxResult> controlledError(AiChatException error) {
        AjaxResult body = AjaxResult.error(error.httpStatus(), error.getMessage());
        body.put("errorCode", error.errorCode());
        if (error.runId() != null) {
            body.put("data", Map.of("chatId", error.chatId(), "runId", error.runId()));
        }
        return ResponseEntity.status(error.httpStatus()).contentType(MediaType.APPLICATION_JSON).body(body);
    }
}
