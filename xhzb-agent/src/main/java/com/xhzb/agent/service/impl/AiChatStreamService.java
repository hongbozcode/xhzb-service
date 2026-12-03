package com.xhzb.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xhzb.agent.domain.AiChatRun;
import com.xhzb.agent.domain.dto.AiChatRequest;
import com.xhzb.agent.domain.vo.AiChatHistory;
import com.xhzb.agent.client.AiChatPythonClient;
import com.xhzb.agent.service.IAiChatSessionService;
import com.xhzb.common.enums.AiChatFailure;
import com.xhzb.common.exception.AiChatFailureException;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.codec.DecodingException;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.stereotype.Service;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/** 编排 Java 权威运行与 Python 流，将终止结果提交后发送给浏览器。 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiChatStreamService {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final Pattern ID = Pattern.compile(AiChatRequest.WIRE_ID);
    private static final int MAX_OUTPUT_CHARS = 48_000;
    private static final int MAX_EVENTS = 10_000;

    private final IAiChatSessionService sessions;
    private final AiChatPythonClient client;
    private final KnowledgeAccessService knowledge;

    /** 在请求线程取得身份、验证上游配置并提交受理事务。 */
    public Flux<ServerSentEvent<JsonNode>> start(long userId, AiChatRequest request, String userToken) {
        IAiChatSessionService.Claim claim = sessions.claim(userId, request, client.timeout());
        AiChatRun run = claim.run();
        return Flux.defer(() -> {
            StreamState state = new StreamState(run, claim.historyDependencies());
            ServerSentEvent<JsonNode> accepted = state.frame("accepted",
                    JSON.objectNode().put("chatId", run.getChatId()).put("requestId", run.getRequestId()));
            return Flux.concat(Mono.just(accepted),
                            Flux.defer(() -> afterAccepted(claim, state, userToken)))
                    .doFinally(signal -> {
                        if (signal == SignalType.CANCEL) {
                            // 响应断开取消 WebClient 订阅。JDBC 收尾另行执行，条件更新保护已提交结果。
                            Schedulers.boundedElastic().schedule(() -> cancel(run));
                        }
                    });
        });
    }

    private Flux<ServerSentEvent<JsonNode>> afterAccepted(IAiChatSessionService.Claim claim, StreamState state,
                                                          String userToken) {
        Duration remaining = Duration.ofMillis(Math.max(0, claim.run().getDeadlineAt() - System.currentTimeMillis()));
        Mono<Object> deadline = Mono.delay(remaining).then(Mono.error(new AiChatFailureException(AiChatFailure.TIMEOUT)));
        Flux<ServerSentEvent<JsonNode>> data = client.stream(claim, userToken)
                .takeUntilOther(deadline)
                // JDBC 归属复核和结果提交不得阻塞上游读取线程。
                .publishOn(Schedulers.boundedElastic(), 16)
                .filter(event -> event.data() != null)
                .takeUntil(event -> "done".equals(event.event()))
                .<ServerSentEvent<JsonNode>>handle((event, sink) -> {
                    if (!sessions.active(state.run)) {
                        sink.error(new AiChatFailureException(AiChatFailure.CANCELLED));
                        return;
                    }
                    ServerSentEvent<JsonNode> outward = state.accept(event);
                    if (outward != null) {
                        sink.next(outward);
                    }
                })
                .onErrorResume(error -> {
                    state.fail(classify(error));
                    return Flux.empty();
                })
                .concatWith(Mono.fromCallable(() -> terminal(state))
                        .subscribeOn(Schedulers.boundedElastic()).flatMapMany(Flux::fromIterable));

        Flux<ServerSentEvent<JsonNode>> heartbeats = Flux.interval(Duration.ofSeconds(5))
                .onBackpressureDrop().map(tick -> ServerSentEvent.<JsonNode>builder().comment("keepalive").build());
        return Flux.merge(data, heartbeats).takeUntil(event -> "done".equals(event.event())
                || ("error".equals(event.event()) && AiChatFailure.PERSISTENCE_FAILED.name()
                .equals(event.data().path("data").path("code").asText())));
    }

    private List<ServerSentEvent<JsonNode>> terminal(StreamState state) {
        if (state.status == null) {
            state.fail(AiChatFailure.UPSTREAM_INTERRUPTED);
        }
        AiChatFailure failure;
        String status;
        try {
            AiChatHistory.Run committed = sessions.finish(state.run, state.status,
                    state.failure == null ? null : state.failure.name(), state.output.toString(),
                    state.citations.toString(), state.dependencies.toString(), state.workflowState);
            status = committed.getStatus();
            failure = "completed".equals(status) ? null
                    : AiChatFailure.fromCode(committed.getErrorCode(), AiChatFailure.CANCELLED);
        } catch (RuntimeException persistenceFailure) {
            log.warn("traceId={} runId={} errorCode=PERSISTENCE_FAILED", state.run.getTraceId(), state.run.getRunId());
            return List.of(state.error(AiChatFailure.PERSISTENCE_FAILED));
        }
        // 浏览器终止帧只能使用 Java 事务返回的最终状态。落库失败时通知客户端查回权威状态。
        ServerSentEvent<JsonNode> done = state.frame("done", JSON.objectNode().put("status", status));
        if (failure == null) {
            return List.of(done);
        }
        return List.of(state.error(failure), done);
    }

    private void cancel(AiChatRun run) {
        try {
            sessions.finish(run, "cancelled", AiChatFailure.CLIENT_DISCONNECTED.name(), null, null, null, null);
        } catch (RuntimeException failure) {
            // 数据库不可用时，租约到期后由后续请求恢复。
            log.warn("traceId={} runId={} errorCode=CANCEL_PERSISTENCE_FAILED", run.getTraceId(), run.getRunId());
        }
    }

    private static AiChatFailure classify(Throwable error) {
        if (error instanceof AiChatFailureException controlled) {
            return controlled.failure();
        }
        if (error instanceof WebClientRequestException) {
            return AiChatFailure.UPSTREAM_UNAVAILABLE;
        }
        if (error instanceof DecodingException) {
            return AiChatFailure.UPSTREAM_PROTOCOL_ERROR;
        }
        return AiChatFailure.INTERNAL;
    }

    private final class StreamState {
        private final AiChatRun run;
        private final Set<String> seen = new HashSet<>();
        private final StringBuilder output = new StringBuilder();
        private final ArrayNode citations = JSON.arrayNode();
        private final ArrayNode dependencies;
        private final Set<String> citationIds = new HashSet<>();
        private AiChatFailure failure;
        private String status;
        private String workflowState;

        private StreamState(AiChatRun run, ArrayNode historical) {
            this.run = run;
            this.dependencies = historical.deepCopy();
        }

        private ServerSentEvent<JsonNode> accept(ServerSentEvent<JsonNode> frame) {
            JsonNode event = frame.data();
            String type = event.path("type").asText();
            String eventId = event.path("eventId").asText();
            JsonNode payload = event.path("data");
            if (!event.path("schemaVersion").isInt() || event.path("schemaVersion").intValue() != 1
                    || !event.path("eventId").isTextual() || !event.path("runId").isTextual()
                    || !run.getRunId().equals(event.path("runId").asText()) || !type.equals(frame.event())
                    || !eventId.equals(frame.id()) || !ID.matcher(eventId).matches() || !payload.isObject()
                    || seen.size() >= MAX_EVENTS || !seen.add(eventId)) {
                throw new AiChatFailureException(AiChatFailure.UPSTREAM_PROTOCOL_ERROR);
            }
            switch (type) {
                case "text_delta" -> {
                    JsonNode text = payload.path("text");
                    if (failure != null || !text.isTextual() || text.asText().isEmpty()
                            || text.asText().length() > MAX_OUTPUT_CHARS - output.length()) {
                        throw new AiChatFailureException(AiChatFailure.UPSTREAM_PROTOCOL_ERROR);
                    }
                    output.append(text.asText());
                    return frame(eventId, type, JSON.objectNode().put("text", text.asText()));
                }
                case "error" -> failure = AiChatFailure.fromCode(payload.path("code").asText(), AiChatFailure.INTERNAL);
                case "citation" -> {
                    // 只转发 Java 签发并验证过的收据，定位权限在浏览器之外复核。
                    if (failure != null || !output.isEmpty() || citationIds.size() >= 5) {
                        throw new AiChatFailureException(AiChatFailure.UPSTREAM_PROTOCOL_ERROR);
                    }
                    ObjectNode verified = knowledge.verifyCitation(run, payload);
                    if (verified == null || !citationIds.add(verified.path("citationId").asText())) {
                        throw new AiChatFailureException(AiChatFailure.KNOWLEDGE_UNAVAILABLE);
                    }
                    citations.add(verified);
                    ObjectNode dependency = JSON.objectNode().put("knowledgeId", verified.path("knowledgeId").asText())
                            .put("sourceVersion", verified.path("sourceVersion").asText())
                            .put("buildId", verified.path("buildId").asText());
                    boolean seenDependency = false;
                    for (JsonNode existing : dependencies) {
                        seenDependency |= existing.equals(dependency);
                    }
                    if (!seenDependency) {
                        dependencies.add(dependency);
                    }
                    return frame(eventId, type, verified);
                }
                case "done" -> {
                    String result = payload.path("status").asText();
                    switch (result) {
                        case "completed" -> {
                            if (failure != null || output.isEmpty()) {
                                throw new AiChatFailureException(AiChatFailure.UPSTREAM_PROTOCOL_ERROR);
                            }
                            workflowState = AiChatWorkflowState.validated(payload.path("workflowState"));
                            status = result;
                        }
                        case "failed" -> fail(failure == null ? AiChatFailure.INTERNAL : failure);
                        case "cancelled" -> {
                            status = result;
                            failure = AiChatFailure.CANCELLED;
                        }
                        default -> throw new AiChatFailureException(AiChatFailure.UPSTREAM_PROTOCOL_ERROR);
                    }
                }
                default -> throw new AiChatFailureException(AiChatFailure.UPSTREAM_PROTOCOL_ERROR);
            }
            return null;
        }

        private void fail(AiChatFailure reason) {
            failure = reason;
            status = reason == AiChatFailure.CANCELLED ? "cancelled" : "failed";
        }

        private ServerSentEvent<JsonNode> error(AiChatFailure reason) {
            return frame("error", JSON.objectNode().put("code", reason.name())
                    .put("message", reason.message()).put("retryable", reason.retryable()));
        }

        private ServerSentEvent<JsonNode> frame(String type, ObjectNode data) {
            return frame(UUID.randomUUID().toString(), type, data);
        }

        private ServerSentEvent<JsonNode> frame(String id, String type, ObjectNode data) {
            JsonNode event = JSON.objectNode().put("schemaVersion", 1).put("eventId", id)
                    .put("runId", run.getRunId()).put("type", type).set("data", data);
            return ServerSentEvent.<JsonNode>builder(event).id(id).event(type).build();
        }
    }
}
