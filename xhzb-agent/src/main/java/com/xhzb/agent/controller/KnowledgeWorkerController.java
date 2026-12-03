package com.xhzb.agent.controller;

import com.xhzb.agent.domain.dto.KnowledgeRequests;
import com.xhzb.agent.service.impl.AiPrivateFileService;
import com.xhzb.agent.service.impl.KnowledgeQueueService;
import com.xhzb.common.annotation.Anonymous;
import com.xhzb.common.exception.ServiceException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.*;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;

/** 专用 Worker 凭据仅在任务控制路由生效，普通用户令牌不能领取或提交。 */
@Anonymous
@RestController
@RequestMapping("/internal/ai/knowledge/jobs")
public class KnowledgeWorkerController {
    private final KnowledgeQueueService queue;
    private final AiPrivateFileService files;
    private final String token;

    public KnowledgeWorkerController(KnowledgeQueueService queue, AiPrivateFileService files,
            @Value("${xhzb.ai.knowledge.worker-token:${XHZB_WORKER_JAVA_TOKEN:}}") String token) {
        this.queue = queue;
        this.files = files;
        this.token = token;
    }

    @PostMapping("/claim")
    public Map<String, Object> claim(HttpServletRequest request, @Valid @RequestBody KnowledgeRequests.Claim body) {
        String trace = authorize(request);
        return envelope(trace, queue.claim(body));
    }

    @PostMapping("/{id}/heartbeat")
    public Map<String, Object> heartbeat(HttpServletRequest request, @PathVariable @Pattern(regexp = KnowledgeRequests.UUID) String id,
                                          @Valid @RequestBody KnowledgeRequests.Heartbeat body) {
        String trace = authorize(request);
        return envelope(trace, queue.heartbeat(id, body));
    }

    @GetMapping("/{id}/source")
    public ResponseEntity<byte[]> source(HttpServletRequest request, @PathVariable @Pattern(regexp = KnowledgeRequests.UUID) String id,
                                          @RequestParam @Pattern(regexp = KnowledgeRequests.UUID) String attemptId) {
        authorize(request);
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .body(files.readVerified(queue.source(id, attemptId)));
    }

    @PostMapping("/{id}/finish")
    public Map<String, Object> finish(HttpServletRequest request, @PathVariable @Pattern(regexp = KnowledgeRequests.UUID) String id,
                                       @Valid @RequestBody KnowledgeRequests.Finish body) {
        String trace = authorize(request);
        return envelope(trace, queue.finish(id, body));
    }

    @GetMapping("/{id}")
    public Map<String, Object> status(HttpServletRequest request, @PathVariable @Pattern(regexp = KnowledgeRequests.UUID) String id,
                                       @RequestParam @Pattern(regexp = KnowledgeRequests.UUID) String attemptId) {
        String trace = authorize(request);
        return envelope(trace, queue.attemptStatus(id, attemptId));
    }

    private String authorize(HttpServletRequest request) {
        String auth = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (token.length() < 32 || token.length() > 256 || !token.matches("[A-Za-z0-9._~+/-]+=*")) {
            throw new ServiceException("Worker 凭据尚未配置", 503);
        }
        if (auth == null || !MessageDigest.isEqual(("Bearer " + token).getBytes(StandardCharsets.US_ASCII),
                auth.getBytes(StandardCharsets.UTF_8))) {
            throw new ServiceException("机器凭据缺失或无效", 401);
        }
        String trace = request.getHeader("X-Trace-Id");
        String deadline = request.getHeader("X-Deadline-At");
        if (trace == null || !trace.matches(KnowledgeRequests.ID) || deadline == null) {
            throw new ServiceException("缺少有效的调用元数据", 400);
        }
        try {
            if (!Instant.parse(deadline).isAfter(Instant.now())) {
                throw new ServiceException("请求超过截止时间", 504);
            }
        } catch (DateTimeParseException ex) {
            throw new ServiceException("调用截止时间无效", 400);
        }
        return trace;
    }

    private static Map<String, Object> envelope(String trace, Object data) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("ok", true);
        result.put("data", data);
        result.put("traceId", trace);
        return result;
    }

    @ExceptionHandler({MethodArgumentNotValidException.class,
            org.springframework.web.method.annotation.HandlerMethodValidationException.class,
            org.springframework.http.converter.HttpMessageNotReadableException.class,
            org.springframework.web.bind.ServletRequestBindingException.class})
    public ResponseEntity<Map<String, Object>> invalid(HttpServletRequest request) {
        return error(request, new ServiceException("请求参数无效", 400));
    }

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<Map<String, Object>> error(HttpServletRequest request, ServiceException error) {
        int status = error.getCode() == null ? 500 : error.getCode();
        String code = switch (status) {
            case 400 -> "INVALID_ARGUMENT";
            case 401 -> "UNAUTHENTICATED";
            case 404 -> "NOT_FOUND";
            case 409 -> "CONFLICT";
            case 504 -> "TIMEOUT";
            default -> "UPSTREAM_UNAVAILABLE";
        };
        String trace = request.getHeader("X-Trace-Id");
        return ResponseEntity.status(status).body(Map.of("ok", false,
                "error", Map.of("code", code, "message", error.getMessage(), "retryable", status >= 500),
                "traceId", trace != null && trace.matches(KnowledgeRequests.ID) ? trace : "unknown"));
    }
}
