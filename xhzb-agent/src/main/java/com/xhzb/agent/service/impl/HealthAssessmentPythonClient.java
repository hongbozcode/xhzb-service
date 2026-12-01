package com.xhzb.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.agent.domain.AiAssessmentRun;
import io.netty.channel.ChannelOption;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.MediaType;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.Mono;
import reactor.netty.http.client.HttpClient;

import java.net.URI;
import java.time.Instant;
import java.util.Map;
import java.util.Set;

/** 单独配置的健康评估 JSON 客户端。 */
@Component
public class HealthAssessmentPythonClient {
    private static final Set<String> KNOWN_ERRORS = Set.of("TIMEOUT", "CAPABILITY_UNAVAILABLE",
            "ASSESSMENT_ABILITY_TIMEOUT", "ASSESSMENT_ABILITY_INVALID_RESULT",
            "ASSESSMENT_ABILITY_MODEL_ERROR", "ASSESSMENT_ABILITY_UNAVAILABLE",
            "ASSESSMENT_MEDICAL_TIMEOUT", "ASSESSMENT_MEDICAL_INVALID_RESULT",
            "ASSESSMENT_MEDICAL_MODEL_ERROR", "ASSESSMENT_MEDICAL_UNAVAILABLE",
            "ASSESSMENT_MEDICAL_INSUFFICIENT_EVIDENCE");
    private final WebClient client;
    private final String token;
    private final long timeoutSeconds;

    public HealthAssessmentPythonClient(
            @Value("${xhzb.ai.assessment.base-url:${XHZB_AI_ASSESSMENT_BASE_URL:http://127.0.0.1:8000}}") URI origin,
            @Value("${xhzb.ai.assessment.token:${XHZB_API_ASSESSMENT_TOKEN:}}") String token,
            @Value("${xhzb.ai.assessment.timeout-seconds:${XHZB_AI_ASSESSMENT_TIMEOUT_SECONDS:90}}") long timeoutSeconds) {
        if (!("http".equals(origin.getScheme()) || "https".equals(origin.getScheme()))
                || origin.getHost() == null || origin.getRawUserInfo() != null
                || origin.getRawQuery() != null || origin.getRawFragment() != null
                || !(origin.getPath().isEmpty() || "/".equals(origin.getPath()))
                || timeoutSeconds < 5 || timeoutSeconds > 180) {
            throw new IllegalArgumentException("无效的健康评估服务地址或超时配置");
        }
        this.token = token;
        this.timeoutSeconds = timeoutSeconds;
        HttpClient transport = HttpClient.create().option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .disableRetry(true).followRedirect(false);
        this.client = WebClient.builder().baseUrl(origin.toString())
                .clientConnector(new ReactorClientHttpConnector(transport))
                .codecs(codecs -> codecs.defaultCodecs().maxInMemorySize(128 * 1024)).build();
    }

    long deadlineAt() {
        if (token.length() < 32 || token.length() > 256 || !token.matches("[A-Za-z0-9._~+/-]+=*")) {
            throw failure("CAPABILITY_UNAVAILABLE");
        }
        return System.currentTimeMillis() + timeoutSeconds * 1000;
    }

    /** Java 传入固定的截止时间，连接和读取均计入本次运行预算。 */
    Mono<JsonNode> assess(AiAssessmentRun run, Map<String, Object> body) {
        return client.post().uri("/v1/assessments/health").contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON)
                .headers(headers -> headers.setBearerAuth(token))
                .header("X-Trace-Id", run.getTraceId())
                .header("X-Actor-User-Id", run.getActorUserId().toString())
                .header("X-Deadline-At", Instant.ofEpochMilli(run.getDeadlineAt()).toString())
                .bodyValue(body)
                .exchangeToMono(response -> response.bodyToMono(JsonNode.class)
                        .switchIfEmpty(Mono.error(failure("UPSTREAM_INVALID_RESULT")))
                        .flatMap(json -> {
                            if (response.statusCode().value() == 200) {
                                return Mono.just(json);
                            }
                            String code = json.path("error").path("code").asText();
                            return Mono.error(failure(KNOWN_ERRORS.contains(code) ? code : "UPSTREAM_UNAVAILABLE"));
                        }))
                .onErrorMap(error -> !(error instanceof AssessmentFailure),
                        error -> failure("UPSTREAM_UNAVAILABLE"));
    }

    static AssessmentFailure failure(String code) {
        return new AssessmentFailure(code);
    }

    static String message(String code) {
        if (code == null) {
            return "评估处理中";
        }
        return switch (code) {
            case "TIMEOUT" -> "评估已超时";
            case "CAPABILITY_UNAVAILABLE" -> "健康评估服务尚未配置或不可用";
            case "PDF_INVALID" -> "体检 PDF 无法解析或超出限制";
            case "PDF_UNAVAILABLE" -> "无法读取私有体检文件";
            case "CANCELLED" -> "评估已取消";
            case "DELETED" -> "评估已删除";
            case "ASSESSMENT_ABILITY_TIMEOUT" -> "能力评级超时";
            case "ASSESSMENT_ABILITY_INVALID_RESULT" -> "能力评级结果未通过校验";
            case "ASSESSMENT_ABILITY_MODEL_ERROR", "ASSESSMENT_ABILITY_UNAVAILABLE" -> "能力评级模型调用失败";
            case "ASSESSMENT_MEDICAL_TIMEOUT" -> "体检分析超时";
            case "ASSESSMENT_MEDICAL_INVALID_RESULT" -> "体检分析结果未通过校验";
            case "ASSESSMENT_MEDICAL_MODEL_ERROR", "ASSESSMENT_MEDICAL_UNAVAILABLE" -> "体检分析模型调用失败";
            case "ASSESSMENT_MEDICAL_INSUFFICIENT_EVIDENCE" -> "体检报告缺少有效检查证据";
            case "UPSTREAM_INVALID_RESULT" -> "评估服务返回的结果未通过校验";
            default -> "评估服务暂时不可用";
        };
    }

    /** 仅在内部传递固定目录中的运行错误码。 */
    static final class AssessmentFailure extends RuntimeException {
        private final String code;

        private AssessmentFailure(String code) {
            super(message(code));
            this.code = code;
        }

        String code() {
            return code;
        }

        ServiceException asServiceException() {
            return new ServiceException(getMessage(), code.contains("TIMEOUT") ? 504 : 502);
        }
    }
}
