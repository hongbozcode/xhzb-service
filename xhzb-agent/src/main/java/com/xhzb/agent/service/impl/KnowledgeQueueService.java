package com.xhzb.agent.service.impl;

import com.xhzb.agent.domain.AiPrivateFile;
import com.xhzb.agent.domain.KnowledgeAttempt;
import com.xhzb.agent.domain.KnowledgeFileVersion;
import com.xhzb.agent.domain.KnowledgeJob;
import com.xhzb.agent.domain.dto.KnowledgeRequests;
import com.xhzb.agent.mapper.AiPrivateFileMapper;
import com.xhzb.agent.mapper.KnowledgeLifecycleMapper;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.nursing.domain.KnowledgeBase;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** 管理任务租约和发布，任何跨存储操作均在事务外进行。 */
@Service
public class KnowledgeQueueService {
    private static final long LEASE = Duration.ofSeconds(30).toMillis();
    private static final long MAX_ATTEMPT = Duration.ofMinutes(15).toMillis();
    private static final long RECONCILE_DELAY = Duration.ofMinutes(20).toMillis();
    private static final int MAX_ATTEMPTS = 4;
    private final KnowledgeLifecycleMapper mapper;
    private final AiPrivateFileMapper files;
    private final TransactionTemplate transactions;
    private final String pipeline;
    private final long retention;

    public KnowledgeQueueService(KnowledgeLifecycleMapper mapper, AiPrivateFileMapper files,
            TransactionTemplate transactions,
            @Value("${xhzb.ai.knowledge.pipeline:bge-m3-hybrid-v1}") String pipeline,
            @Value("${xhzb.ai.knowledge.retention-days:90}") int retentionDays) {
        if (!pipeline.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,63}") || retentionDays < 1) {
            throw new IllegalArgumentException("知识流水线版本或原文保留期限无效");
        }
        this.mapper = mapper;
        this.files = files;
        this.transactions = transactions;
        this.pipeline = pipeline;
        this.retention = Duration.ofDays(retentionDays).toMillis();
    }

    /** 同一知识行串行化解析提交、换源和删除。 */
    @Transactional
    public Map<String, Object> submit(long id, String requestId) {
        KnowledgeBase document = requireDocument(mapper.lockDocument(id));
        String previous = mapper.requestJob(id, requestId);
        long now = System.currentTimeMillis();
        if (previous != null) {
            KnowledgeJob job = mapper.lockJob(previous);
            expire(job, now);
            return summary(document, job);
        }
        KnowledgeJob job = currentJob(document);
        if (job != null) {
            expire(job, now);
        }
        if (job == null || !pending(job)) {
            Long version = document.getSourceVersion();
            if (version == null || privateSource(id, version) == null) {
                throw new ServiceException("请先为该知识上传并保存私有 PDF", 409);
            }
            job = new KnowledgeJob();
            job.setJobId(id());
            job.setKnowledgeId(id);
            job.setJobType("build");
            job.setSourceVersion(version);
            job.setRequestId(requestId);
            job.setPipelineVersion(pipeline);
            job.setStatus("queued");
            job.setAvailableAt(now);
            mapper.insertJob(job);
            mapper.pointToJob(id, job.getJobId());
        }
        mapper.registerRequest(id, requestId, job.getJobId());
        return summary(document, job);
    }

    @Transactional
    public Map<String, Object> status(long id) {
        KnowledgeBase document = requireDocument(mapper.lockDocument(id));
        KnowledgeJob job = currentJob(document);
        if (job != null) {
            expire(job, System.currentTimeMillis());
        }
        return summary(document, job);
    }

    public Map<String, Object> claim(KnowledgeRequests.Claim request) {
        String requestedPipeline = request.getPipelineVersion() == null ? pipeline : request.getPipelineVersion();
        long now = System.currentTimeMillis();
        for (KnowledgeAttempt attempt : mapper.dueReconciliation(now, requestedPipeline)) {
            KnowledgeJob job = mapper.job(attempt.getJobId());
            transactions.executeWithoutResult(tx -> {
                KnowledgeBase document = mapper.lockDocument(job.getKnowledgeId());
                KnowledgeJob cleanup = mapper.lockCleanup(attempt.getBuildId());
                if (cleanup != null) {
                    expire(cleanup, now);
                    if ("running".equals(cleanup.getStatus())) {
                        // 已开始的删除可能早于迟到写入。等它结束后再登记一次删除。
                        return;
                    }
                }
                if (mapper.takeReconciliation(attempt.getAttemptId(), now) == 1) {
                    cleanup(document, attempt.getBuildId(), now);
                }
            });
        }
        for (KnowledgeJob candidate : mapper.claimable(now, requestedPipeline)) {
            Map<String, Object> lease = transactions.execute(tx -> lease(candidate, request.getWorkerId()));
            if (lease != null) {
                return lease;
            }
        }
        return null;
    }

    private Map<String, Object> lease(KnowledgeJob candidate, String workerId) {
        KnowledgeBase document = mapper.lockDocument(candidate.getKnowledgeId());
        KnowledgeJob job = mapper.lockJob(candidate.getJobId());
        long now = System.currentTimeMillis();
        expire(job, now);
        // 候选查询只是提示。持文档锁重读任务后才能分配唯一有效尝试。
        if (!"queued".equals(job.getStatus()) || job.getAvailableAt() > now) {
            return null;
        }
        boolean build = "build".equals(job.getJobType());
        if (build ? !targetCurrent(document, job) : Objects.equals(document.getActiveBuildId(), job.getTargetBuildId())) {
            job.setStatus("cancelled");
            mapper.updateJob(job);
            return null;
        }
        AiPrivateFile source = build ? privateSource(job.getKnowledgeId(), job.getSourceVersion()) : null;
        if (build && source == null) {
            job.setStatus("failed");
            job.setErrorCode("SOURCE_UNAVAILABLE");
            mapper.updateJob(job);
            return null;
        }
        KnowledgeAttempt attempt = new KnowledgeAttempt();
        attempt.setAttemptId(id());
        attempt.setJobId(job.getJobId());
        attempt.setBuildId(build ? id() : job.getTargetBuildId());
        attempt.setWorkerId(workerId);
        attempt.setStatus("running");
        attempt.setHardDeadline(now + MAX_ATTEMPT);
        mapper.insertAttempt(attempt);
        job.setAttemptId(attempt.getAttemptId());
        job.setAttemptCount(Math.min(job.getAttemptCount() + 1, 20));
        job.setLeaseUntil(now + LEASE);
        job.setStatus("running");
        job.setStage(build ? "downloading" : "cleaning");
        job.setErrorCode(null);
        mapper.updateJob(job);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("jobId", job.getJobId());
        result.put("jobType", job.getJobType());
        result.put("attemptId", attempt.getAttemptId());
        result.put("knowledgeId", job.getKnowledgeId().toString());
        result.put("buildId", attempt.getBuildId());
        result.put("leaseExpiresAt", instant(job.getLeaseUntil()));
        result.put("deadlineAt", instant(attempt.getHardDeadline()));
        if (source != null) {
            result.put("sourceVersion", job.getSourceVersion().toString());
            result.put("sourceSha256", source.getSha256());
            result.put("sourceSizeBytes", source.getByteSize());
            result.put("pipelineVersion", job.getPipelineVersion());
        }
        return result;
    }

    @Transactional
    public Map<String, Object> heartbeat(String jobId, KnowledgeRequests.Heartbeat request) {
        Locked locked = lock(jobId, request.getAttemptId());
        long now = System.currentTimeMillis();
        requireLease(locked, now);
        KnowledgeJob job = locked.job();
        if ("cleanup".equals(job.getJobType()) != "cleaning".equals(request.getStage())) {
            throw new ServiceException("阶段与任务类型不符", 400);
        }
        job.setStage(request.getStage());
        job.setLeaseUntil(Math.min(locked.attempt().getHardDeadline(), now + LEASE));
        mapper.updateJob(job);
        return Map.of("jobId", jobId, "attemptId", request.getAttemptId(), "leaseExpiresAt", instant(job.getLeaseUntil()));
    }

    /** 只固定已登记且租约有效的文件，读取 OSS 时不再占数据库锁。 */
    @Transactional
    public AiPrivateFile source(String jobId, String attemptId) {
        Locked locked = lock(jobId, attemptId);
        requireLease(locked, System.currentTimeMillis());
        KnowledgeJob job = locked.job();
        if (!"build".equals(job.getJobType())) {
            throw new ServiceException("该任务没有源文件", 404);
        }
        AiPrivateFile file = privateSource(job.getKnowledgeId(), job.getSourceVersion());
        if (file == null) {
            throw new ServiceException("私有源文件不存在", 404);
        }
        return file;
    }

    /** 只有未过期且仍指向该文件版本的尝试可切换活动构建。 */
    @Transactional
    public Map<String, Object> finish(String jobId, KnowledgeRequests.Finish request) {
        Locked locked = lock(jobId, request.getAttemptId());
        KnowledgeJob job = locked.job();
        KnowledgeAttempt attempt = locked.attempt();
        KnowledgeBase document = locked.document();
        boolean build = "build".equals(job.getJobType());
        validateFinish(request, attempt, build);
        if ("completed".equals(attempt.getStatus())) {
            if ("failed".equals(request.getResult()) || (build && (
                    !Objects.equals(attempt.getChunkCount(), request.getManifest().getChunkCount())
                    || !Objects.equals(attempt.getManifestSha256(), request.getManifest().getManifestSha256())))) {
                throw conflict();
            }
            return state(locked);
        }
        if ("failed".equals(attempt.getStatus())) {
            if (!"failed".equals(request.getResult())) {
                throw conflict();
            }
            return state(locked);
        }
        long now = System.currentTimeMillis();
        requireLease(locked, now);
        if ("failed".equals(request.getResult())) {
            rejectAttempt(job, attempt, "failed", request.getError().getCode(), request.getError().getRetryable(), now);
        } else {
            if (build) {
                KnowledgeRequests.Manifest manifest = request.getManifest();
                attempt.setChunkCount(manifest.getChunkCount());
                attempt.setManifestSha256(manifest.getManifestSha256());
                if (mapper.publish(document.getId(), jobId, job.getSourceVersion(), attempt.getBuildId()) != 1) {
                    throw conflict();
                }
                cleanupAfterPublish(document, now);
                document.setActiveBuildId(attempt.getBuildId());
            }
            attempt.setStatus("completed");
            mapper.closeAttempt(attempt, null);
            job.setStatus("completed");
            job.setStage(build ? "verifying" : "cleaning");
            job.setLeaseUntil(null);
            mapper.updateJob(job);
        }
        return state(locked);
    }

    @Transactional
    public Map<String, Object> attemptStatus(String jobId, String attemptId) {
        Locked locked = lock(jobId, attemptId);
        expire(locked.job(), System.currentTimeMillis());
        // 过期回收会同时更新尝试行，查询返回本次尝试的最终记录。
        return state(new Locked(locked.document(), locked.job(), mapper.attempt(attemptId)));
    }

    long retireAt(long now) {
        return now + retention;
    }

    void invalidate(KnowledgeBase document, long now) {
        KnowledgeJob job = currentJob(document);
        if (job == null || !pending(job)) {
            return;
        }
        if ("running".equals(job.getStatus())) {
            rejectAttempt(job, mapper.attempt(job.getAttemptId()), "cancelled", "SOURCE_REPLACED", false, now);
        }
        job.setStatus("cancelled");
        job.setLeaseUntil(null);
        mapper.updateJob(job);
    }

    void cleanup(KnowledgeBase document, String buildId, long now) {
        if (buildId == null || buildId.equals(document.getActiveBuildId())) {
            return;
        }
        KnowledgeJob build = mapper.buildJob(buildId);
        mapper.queueCleanup(id(), document.getId(), build.getPipelineVersion(), buildId, now);
    }

    private void cleanupAfterPublish(KnowledgeBase document, long now) {
        String previous = document.getActiveBuildId();
        Long version = document.getActiveSourceVersion();
        // 新指针已写入，旧向量能清理；旧原文按版本保留供历史引用访问。
        document.setActiveBuildId(null);
        cleanup(document, previous, now);
        if (version != null && !version.equals(document.getSourceVersion())) {
            mapper.retireVersion(document.getId(), version, retireAt(now));
        }
    }

    private void expire(KnowledgeJob job, long now) {
        if ("running".equals(job.getStatus()) && job.getLeaseUntil() <= now) {
            rejectAttempt(job, mapper.attempt(job.getAttemptId()), "expired", "LEASE_EXPIRED", true, now);
        }
    }

    private void rejectAttempt(KnowledgeJob job, KnowledgeAttempt attempt, String status, String error,
                               boolean retry, long now) {
        attempt.setStatus(status);
        Long reconcile = "build".equals(job.getJobType()) ? attempt.getHardDeadline() + RECONCILE_DELAY : null;
        // 先精确清理失败构建，超过本次最大执行时间后再扫一次，覆盖迟到写入。
        mapper.closeAttempt(attempt, reconcile);
        if (reconcile != null) {
            KnowledgeBase document = mapper.lockDocument(job.getKnowledgeId());
            cleanup(document, attempt.getBuildId(), now);
        }
        boolean retryJob = "cleanup".equals(job.getJobType()) || (retry && job.getAttemptCount() < MAX_ATTEMPTS);
        job.setStatus(retryJob ? "queued" : ("cancelled".equals(status) ? "cancelled" : "failed"));
        job.setAvailableAt(now + (1000L << Math.min(job.getAttemptCount(), 8)));
        job.setLeaseUntil(null);
        job.setErrorCode(error);
        mapper.updateJob(job);
    }

    private static void validateFinish(KnowledgeRequests.Finish request, KnowledgeAttempt attempt, boolean build) {
        boolean valid = switch (request.getResult()) {
            case "built" -> build && request.getError() == null && request.getManifest() != null
                    && attempt.getBuildId().equals(request.getManifest().getBuildId());
            case "cleaned" -> !build && request.getError() == null && request.getManifest() == null;
            case "failed" -> request.getError() != null && request.getManifest() == null;
            default -> false;
        };
        if (!valid) {
            throw new ServiceException("任务回执无效", 400);
        }
    }

    private Locked lock(String jobId, String attemptId) {
        KnowledgeJob candidate = mapper.job(jobId);
        if (candidate == null) {
            throw new ServiceException("任务不存在", 404);
        }
        KnowledgeBase document = mapper.lockDocument(candidate.getKnowledgeId());
        KnowledgeJob job = mapper.lockJob(jobId);
        KnowledgeAttempt attempt = mapper.attempt(attemptId);
        if (attempt == null || !jobId.equals(attempt.getJobId())) {
            throw new ServiceException("尝试不存在", 404);
        }
        return new Locked(document, job, attempt);
    }

    private static void requireLease(Locked locked, long now) {
        KnowledgeJob job = locked.job();
        if (!"running".equals(job.getStatus()) || !locked.attempt().getAttemptId().equals(job.getAttemptId())
                || job.getLeaseUntil() <= now || locked.attempt().getHardDeadline() <= now
                || ("build".equals(job.getJobType()) && !targetCurrent(locked.document(), job))
                || ("cleanup".equals(job.getJobType())
                    && job.getTargetBuildId().equals(locked.document().getActiveBuildId()))) {
            throw conflict();
        }
    }

    private static boolean targetCurrent(KnowledgeBase document, KnowledgeJob job) {
        return document.getDeletedAt() == null && job.getJobId().equals(document.getCurrentJobId())
                && job.getSourceVersion().equals(document.getSourceVersion());
    }

    private AiPrivateFile privateSource(long id, long version) {
        KnowledgeFileVersion file = mapper.version(id, version);
        return file == null || file.getFileId() == null || file.getPurgedAt() != null ? null
                : files.selectById(file.getFileId());
    }

    private KnowledgeJob currentJob(KnowledgeBase document) {
        return document.getCurrentJobId() == null ? null : mapper.lockJob(document.getCurrentJobId());
    }

    static KnowledgeBase requireDocument(KnowledgeBase document) {
        if (document == null || document.getDeletedAt() != null) {
            throw new ServiceException("知识记录不存在", 404);
        }
        return document;
    }

    private static boolean pending(KnowledgeJob job) {
        return "running".equals(job.getStatus()) || "queued".equals(job.getStatus());
    }

    private static Map<String, Object> summary(KnowledgeBase document, KnowledgeJob job) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("jobId", job == null ? null : job.getJobId());
        result.put("requestId", job == null ? null : job.getRequestId());
        result.put("status", job == null ? "unparsed" : job.getStatus());
        result.put("stage", job == null ? null : job.getStage());
        result.put("errorCode", job == null ? null : job.getErrorCode());
        result.put("sourceVersion", Objects.toString(document.getSourceVersion(), null));
        result.put("targetSourceVersion", job == null ? null : Objects.toString(job.getSourceVersion(), null));
        result.put("activeSourceVersion", Objects.toString(document.getActiveSourceVersion(), null));
        result.put("activeBuildId", document.getActiveBuildId());
        return result;
    }

    private static Map<String, Object> state(Locked locked) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("jobId", locked.job().getJobId());
        result.put("attemptId", locked.attempt().getAttemptId());
        result.put("status", locked.job().getStatus());
        result.put("attemptStatus", locked.attempt().getStatus());
        result.put("activeBuildId", locked.document().getActiveBuildId());
        return result;
    }

    private static String id() {
        return UUID.randomUUID().toString();
    }

    private static String instant(long millis) {
        return Instant.ofEpochMilli(millis).toString();
    }

    private static ServiceException conflict() {
        return new ServiceException("尝试已失效或任务状态冲突", 409);
    }

    private record Locked(KnowledgeBase document, KnowledgeJob job, KnowledgeAttempt attempt) {}
}
