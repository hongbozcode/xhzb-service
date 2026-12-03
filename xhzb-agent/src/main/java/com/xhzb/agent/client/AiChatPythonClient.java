package com.xhzb.agent.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.xhzb.agent.config.AiChatMvcConfig;
import com.xhzb.agent.domain.AiChatRun;
import com.xhzb.agent.service.IAiChatSessionService;
import com.xhzb.common.enums.AiChatFailure;
import com.xhzb.common.exception.AiChatException;
import com.xhzb.common.exception.AiChatFailureException;
import io.netty.channel.ChannelOption;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Flux;
import reactor.netty.http.client.HttpClient;

import java.net.URI;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.regex.Pattern;

/** 固定服务地址的 Python 客服客户端。 */
@Component
public class AiChatPythonClient {
    private static final ParameterizedTypeReference<ServerSentEvent<JsonNode>> EVENTS =
            new ParameterizedTypeReference<>() {};
    private static final Pattern TOKEN = Pattern.compile("[A-Za-z0-9._~+/-]+=*");
    private final WebClient client;
    private final String token;
    private final Duration timeout;

    public AiChatPythonClient(
            @Value("${xhzb.ai.chat.base-url:${XHZB_AI_CHAT_BASE_URL:http://127.0.0.1:8000}}") URI origin,
            @Value("${xhzb.ai.chat.token:${XHZB_API_CHAT_TOKEN:}}") String token,
            @Value("${xhzb.ai.chat.timeout-seconds:${XHZB_AI_CHAT_TIMEOUT_SECONDS:60}}") long timeoutSeconds) {
        if (!("http".equals(origin.getScheme()) || "https".equals(origin.getScheme()))
                || origin.getHost() == null || origin.getUserInfo() != null
                || origin.getQuery() != null || origin.getFragment() != null) {
            throw new IllegalArgumentException("无效的 Python 客服服务地址");
        }
        if (timeoutSeconds < 5 || timeoutSeconds > AiChatMvcConfig.MAX_RUN_SECONDS) {
            throw new IllegalArgumentException("Python 客服运行超时须在 5 至 180 秒之间");
        }
        this.token = token;
        this.timeout = Duration.ofSeconds(timeoutSeconds);
        // 取消订阅时丢弃尚未读完的 SSE 连接。关闭传输层的隐式重试，避免重复 POST。
        HttpClient transport = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .disableRetry(true).followRedirect(false);
        this.client = WebClient.builder().baseUrl(origin.toString())
                .clientConnector(new ReactorClientHttpConnector(transport)).build();
    }

    /** 缺机器凭据时在数据库受理和打开 SSE 之前返回受控失败。 */
    public Duration timeout() {
        if (token.length() < 32 || token.length() > 256 || !TOKEN.matcher(token).matches()) {
            throw new AiChatException(503, "CAPABILITY_UNAVAILABLE", "客服服务尚未配置");
        }
        return timeout;
    }

    /** 凭据、用户标识和总截止时间来自服务端，统一发送到固定内部路径。 */
    public Flux<ServerSentEvent<JsonNode>> stream(IAiChatSessionService.Claim claim, String userToken) {
        AiChatRun run = claim.run();
        Map<String, Object> body = new java.util.LinkedHashMap<>(Map.of(
                "schemaVersion", 1, "requestId", run.getRequestId(), "runId", run.getRunId(),
                "chatId", run.getChatId(), "prompt", claim.prompt(), "history", claim.history()));
        if (claim.previousState() != null) {
            body.put("previousState", claim.previousState());
        }
        return client.post().uri("/v1/chat/runs").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.TEXT_EVENT_STREAM)
                .headers(headers -> {
                    headers.setBearerAuth(token);
                    if (userToken != null && userToken.length() <= 4096 && TOKEN.matcher(userToken).matches()) {
                        headers.set("X-User-Token", userToken);
                    }
                })
                .header("X-Trace-Id", run.getTraceId())
                .header("X-Actor-User-Id", run.getOwnerUserId().toString())
                .header("X-Deadline-At", Instant.ofEpochMilli(run.getDeadlineAt()).toString())
                .bodyValue(body)
                .exchangeToFlux(response -> {
                    int status = response.statusCode().value();
                    if (status != 200) {
                        AiChatFailure reason = switch (status) {
                            case 400 -> AiChatFailure.INVALID_ARGUMENT;
                            case 401, 403 -> AiChatFailure.UPSTREAM_AUTH_FAILED;
                            case 429 -> AiChatFailure.RATE_LIMITED;
                            case 504 -> AiChatFailure.TIMEOUT;
                            case 502, 503 -> AiChatFailure.UPSTREAM_UNAVAILABLE;
                            default -> AiChatFailure.UPSTREAM_REQUEST_REJECTED;
                        };
                        return Flux.error(new AiChatFailureException(reason));
                    }
                    if (response.headers().contentType().filter(MediaType.TEXT_EVENT_STREAM::isCompatibleWith).isEmpty()) {
                        return Flux.error(new AiChatFailureException(AiChatFailure.UPSTREAM_PROTOCOL_ERROR));
                    }
                    return response.bodyToFlux(EVENTS);
                });
    }
}
