package com.xhzb.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.xhzb.agent.domain.AiChatMessage;
import com.xhzb.agent.domain.AiChatRun;
import com.xhzb.agent.domain.AiChatSession;
import com.xhzb.agent.domain.dto.AiChatRequest;
import com.xhzb.agent.domain.vo.AiChatHistory;
import com.xhzb.agent.mapper.AiChatMapper;
import com.xhzb.agent.service.IAiChatSessionService;
import com.xhzb.common.exception.AiChatException;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** 以会话行锁和请求唯一键协调跨实例的运行受理与落库。 */
@Service
@RequiredArgsConstructor
public class AiChatSessionServiceImpl implements IAiChatSessionService {
    private static final String RUNNING = "running";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final AiChatMapper mapper;
    private final TransactionTemplate transactions;
    private final KnowledgeAccessService knowledge;

    @Override
    public Claim claim(long userId, AiChatRequest request, Duration timeout) {
        String prompt = request.getPrompt().strip();
        String fingerprint = fingerprint(request.getChatId(), prompt);
        try {
            return transactions.execute(status -> reserve(userId, request, prompt, fingerprint, timeout));
        } catch (DuplicateKeyException conflict) {
            // 同一用户跨会话并发提交同一键时，等待失败事务回滚再读获胜方，避免遗留空会话。
            checkExisting(userId, request.getRequestId(), fingerprint);
            throw conflict;
        }
    }

    private Claim reserve(long userId, AiChatRequest request, String prompt, String fingerprint, Duration timeout) {
        checkExisting(userId, request.getRequestId(), fingerprint);
        long now = System.currentTimeMillis();
        AiChatSession session;
        if (request.getChatId() == null) {
            session = new AiChatSession();
            session.setChatId(UUID.randomUUID().toString());
            session.setOwnerUserId(userId);
            int titleLength = Math.min(prompt.codePointCount(0, prompt.length()), 64);
            session.setTitle(prompt.substring(0, prompt.offsetByCodePoints(0, titleLength)));
            session.setUpdatedAt(now);
            mapper.insertSession(session);
        } else {
            session = requireSession(mapper.lockSession(request.getChatId(), userId));
        }
        now = System.currentTimeMillis();
        AiChatRun active = expireSlot(session, now);
        String chatId = session.getChatId();
        String runId = UUID.randomUUID().toString();
        if (active != null && active.getRequestId().equals(request.getRequestId())) {
            reportExisting(active, fingerprint);
        }
        // 会话在行锁内领取，条件更新防止活动运行被覆盖。
        if (mapper.claimSlot(chatId, userId, runId, now) != 1) {
            throw new AiChatException(409, "CHAT_BUSY", "该会话有一条正在进行的回复");
        }
        AiChatRun run = new AiChatRun();
        run.setRunId(runId);
        run.setChatId(chatId);
        run.setOwnerUserId(userId);
        run.setRequestId(request.getRequestId());
        run.setInputHash(fingerprint);
        run.setTraceId(UUID.randomUUID().toString());
        run.setStatus(RUNNING);
        run.setDeadlineAt(now + timeout.toMillis());
        mapper.insertRun(run);
        mapper.insertMessage(chatId, runId, "user", prompt, null, null, null);
        return buildContext(run, prompt);
    }

    private void checkExisting(long userId, String requestId, String fingerprint) {
        AiChatRun existing = mapper.findRequest(userId, requestId);
        if (existing == null) {
            return;
        }
        requireSession(mapper.findSession(existing.getChatId(), userId));
        reportExisting(existing, fingerprint);
    }

    private static void reportExisting(AiChatRun existing, String fingerprint) {
        if (!existing.getInputHash().equals(fingerprint)) {
            throw new AiChatException(409, "IDEMPOTENCY_CONFLICT", "请求键已绑定其他输入");
        }
        throw new AiChatException(409, "REQUEST_ALREADY_ACCEPTED", "请求已受理，请查询原运行",
                existing.getChatId(), existing.getRunId());
    }

    private static String fingerprint(String chatId, String prompt) {
        try {
            byte[] input = (Objects.toString(chatId, "") + "\0" + prompt).getBytes(StandardCharsets.UTF_8);
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 unavailable", impossible);
        }
    }

    @Override
    public List<AiChatHistory.Summary> list(long userId) {
        return mapper.list(userId, System.currentTimeMillis());
    }

    @Override
    public AiChatHistory detail(long userId, String chatId, String runId) {
        return transactions.execute(status -> {
            AiChatSession session = requireSession(mapper.lockSession(chatId, userId));
            expireSlot(session, System.currentTimeMillis());
            String selected = runId == null ? session.getLatestRunId() : runId;
            AiChatRun run = selected == null ? null : mapper.findRun(selected);
            if (runId != null && (run == null || !chatId.equals(run.getChatId()))) {
                throw new AiChatException(404, "NOT_FOUND", "找不到运行");
            }
            List<AiChatHistory.Message> messages = mapper.history(chatId).stream()
                    .map(item -> visibleMessage(userId, item)).toList();
            return new AiChatHistory(chatId, session.getTitle(), session.getUpdatedAt(), messages, view(run));
        });
    }

    private AiChatHistory.Message visibleMessage(long actor, AiChatMessage item) {
        JsonNode citations = json(item.getCitationsJson());
        boolean visible = visible(actor, item, citations);
        List<JsonNode> references = new ArrayList<>();
        if (visible) {
            citations.forEach(references::add);
        }
        String content = visible ? item.getContent() : "当前无法查看此回复所依赖的资料。";
        return new AiChatHistory.Message(item.getMessageId().toString(), item.getRunId(),
                item.getRole(), content, references);
    }

    private boolean visible(long actor, AiChatMessage item, JsonNode citations) {
        JsonNode dependencies = json(item.getDependenciesJson());
        return citations.isArray() && (citations.isEmpty() || !dependencies.isEmpty())
                && knowledge.dependenciesVisible(actor, dependencies);
    }

    private Claim buildContext(AiChatRun run, String prompt) {
        List<AiChatMessage> recent = mapper.completedContext(run.getChatId());
        List<HistoryMessage> messages = new ArrayList<>();
        Set<JsonNode> dependencies = new LinkedHashSet<>();
        int remaining = 24_000;
        JsonNode previousState = null;
        // 只纳入完整且授权的对话轮。该轮传给模型的依赖也写入新答案，避免衍生正文绕过撤权。
        for (int i = 0; i + 1 < recent.size() && messages.size() < 16; i += 2) {
            AiChatMessage assistant = recent.get(i);
            AiChatMessage user = recent.get(i + 1);
            if (!"assistant".equals(assistant.getRole()) || !"user".equals(user.getRole())
                    || !assistant.getRunId().equals(user.getRunId())
                    || !visible(run.getOwnerUserId(), assistant, json(assistant.getCitationsJson()))) {
                continue;
            }
            JsonNode workflow = json(assistant.getWorkflowStateJson());
            if (i == 0 && workflow.isObject()) {
                previousState = workflow;
            }
            // 护理目录的历史正文不会被下轮模型复用，候选记录通过当前权限重查。
            String answer = "nursing".equals(workflow.path("workflow").asText())
                    ? "本轮已查询护理目录。" : assistant.getContent();
            int size = answer.length() + user.getContent().length();
            if (size > remaining || answer.length() > 12_000 || user.getContent().length() > 12_000) {
                break;
            }
            Set<JsonNode> combined = new LinkedHashSet<>(dependencies);
            json(assistant.getDependenciesJson()).forEach(combined::add);
            if (combined.size() > 123) {
                break;
            }
            dependencies = combined;
            remaining -= size;
            messages.add(new HistoryMessage("assistant", answer));
            messages.add(new HistoryMessage("user", user.getContent()));
        }
        Collections.reverse(messages);
        return new Claim(run, prompt, List.copyOf(messages), JSON.createArrayNode().addAll(dependencies), previousState);
    }

    private static JsonNode json(String stored) {
        if (stored == null) {
            return JSON.createArrayNode();
        }
        try {
            return JSON.readTree(stored);
        } catch (com.fasterxml.jackson.core.JsonProcessingException ex) {
            return com.fasterxml.jackson.databind.node.NullNode.getInstance();
        }
    }

    @Override
    public void delete(long userId, String chatId) {
        transactions.executeWithoutResult(status -> {
            AiChatSession session = requireSession(mapper.lockSession(chatId, userId));
            long now = System.currentTimeMillis();
            // 隐藏会话与取消活动运行同事务提交，迟到结果无法再落库。
            mapper.deleteSession(chatId, userId, now);
            if (session.getActiveRunId() != null) {
                mapper.finishRun(session.getActiveRunId(), "cancelled", "CHAT_DELETED", now);
            }
        });
    }

    @Override
    public boolean active(AiChatRun run) {
        return mapper.active(run.getChatId(), run.getOwnerUserId(), run.getRunId(), System.currentTimeMillis());
    }

    @Override
    public AiChatHistory.Run finish(AiChatRun run, String status, String errorCode, String output,
                                    String citations, String dependencies, String workflowState) {
        return transactions.execute(ignored -> {
            // 最终入库前重查整个依赖集合，包含本轮证据及传入模型的历史答案来源。
            boolean visible = !"completed".equals(status)
                    || knowledge.dependenciesVisible(run.getOwnerUserId(), json(dependencies));
            String outcome = visible ? status : "failed";
            String failure = visible ? errorCode : "KNOWLEDGE_UNAVAILABLE";
            AiChatSession session = mapper.lockSession(run.getChatId(), run.getOwnerUserId());
            long now = System.currentTimeMillis();
            if (session != null && run.getRunId().equals(session.getActiveRunId())) {
                expireSlot(session, now);
                if (run.getRunId().equals(session.getActiveRunId())
                        && mapper.finishRun(run.getRunId(), outcome, failure, now) == 1) {
                    if ("completed".equals(outcome)) {
                        mapper.insertMessage(run.getChatId(), run.getRunId(), "assistant", output, citations, dependencies, workflowState);
                    }
                    mapper.releaseSlot(run.getChatId(), run.getRunId(), now);
                }
            }
            return view(mapper.findRun(run.getRunId()));
        });
    }

    private AiChatRun expireSlot(AiChatSession session, long now) {
        if (session.getActiveRunId() == null) {
            return null;
        }
        // 与会话锁一样做当前读，避免使用受理前幂等查询建立的旧快照。
        AiChatRun current = mapper.lockRun(session.getActiveRunId());
        if (current != null && RUNNING.equals(current.getStatus()) && current.getDeadlineAt() > now) {
            return current;
        }
        if (current != null && RUNNING.equals(current.getStatus())) {
            mapper.finishRun(current.getRunId(), "failed", "TIMEOUT", now);
        }
        // 崩溃后由下一次访问回收，只有同一运行仍占用时才允许释放。
        mapper.releaseSlot(session.getChatId(), session.getActiveRunId(), now);
        session.setActiveRunId(null);
        session.setUpdatedAt(now);
        return null;
    }

    private static AiChatSession requireSession(AiChatSession session) {
        if (session == null) {
            throw new AiChatException(404, "NOT_FOUND", "找不到会话");
        }
        return session;
    }

    private static AiChatHistory.Run view(AiChatRun run) {
        return run == null ? null
                : new AiChatHistory.Run(run.getRunId(), run.getRequestId(), run.getStatus(), run.getErrorCode());
    }
}
