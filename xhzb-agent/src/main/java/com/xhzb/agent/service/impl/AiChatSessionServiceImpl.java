package com.xhzb.agent.service.impl;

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
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** 以会话行锁和请求唯一键协调跨实例的运行受理与落库。 */
@Service
@RequiredArgsConstructor
public class AiChatSessionServiceImpl implements IAiChatSessionService {
    private static final String RUNNING = "running";
    private final AiChatMapper mapper;
    private final TransactionTemplate transactions;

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
        mapper.insertMessage(chatId, runId, "user", prompt, null, null);
        List<HistoryMessage> context = new ArrayList<>(mapper.completedContext(chatId).stream()
                .map(message -> new HistoryMessage(message.getRole(), message.getContent())).toList());
        Collections.reverse(context);
        return new Claim(run, prompt, List.copyOf(context));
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
                    .map(AiChatSessionServiceImpl::visibleMessage).toList();
            return new AiChatHistory(chatId, session.getTitle(), session.getUpdatedAt(), messages, view(run));
        });
    }

    private static AiChatHistory.Message visibleMessage(AiChatMessage item) {
        // 保存引用和依赖，A16 接入业务权限复核前，对相关正文实行默认拒绝。
        String content = hasDependencies(item) ? "当前无法查看此回复所依赖的资料。" : item.getContent();
        return new AiChatHistory.Message(item.getMessageId().toString(), item.getRunId(),
                item.getRole(), content, List.of());
    }

    private static boolean hasDependencies(AiChatMessage item) {
        return (item.getDependenciesJson() != null && !"[]".equals(item.getDependenciesJson()))
                || (item.getCitationsJson() != null && !"[]".equals(item.getCitationsJson()));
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
                                    String citations, String dependencies) {
        return transactions.execute(ignored -> {
            AiChatSession session = mapper.lockSession(run.getChatId(), run.getOwnerUserId());
            long now = System.currentTimeMillis();
            if (session != null && run.getRunId().equals(session.getActiveRunId())) {
                expireSlot(session, now);
                if (run.getRunId().equals(session.getActiveRunId())
                        && mapper.finishRun(run.getRunId(), status, errorCode, now) == 1) {
                    if ("completed".equals(status)) {
                        mapper.insertMessage(run.getChatId(), run.getRunId(), "assistant", output, citations, dependencies);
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
