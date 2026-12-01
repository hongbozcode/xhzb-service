package com.xhzb.agent.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.common.utils.SecurityUtils;
import com.xhzb.agent.domain.AiAssessmentRun;
import com.xhzb.agent.domain.AiPrivateFile;
import com.xhzb.agent.domain.AssessmentState;
import com.xhzb.nursing.domain.HealthAssessmentReport;
import com.xhzb.nursing.domain.dto.ElderAssessmentDto;
import com.xhzb.agent.domain.dto.AssessmentSubmission;
import com.xhzb.agent.domain.vo.AssessmentRunView;
import com.xhzb.agent.mapper.AiAssessmentRunMapper;
import com.xhzb.agent.mapper.AssessmentStateMapper;
import com.xhzb.nursing.service.IHealthAssessmentReportService;
import jakarta.annotation.PreDestroy;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import reactor.core.publisher.Mono;
import reactor.core.scheduler.Scheduler;
import reactor.core.scheduler.Schedulers;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeoutException;

import static com.xhzb.agent.service.impl.HealthAssessmentPythonClient.failure;
import static com.xhzb.agent.service.impl.HealthAssessmentPythonClient.message;

/** 持久受理、异步评估和原子发布报告。 */
@Service
public class HealthAssessmentRunService {
    private final HealthAssessmentServiceImpl assessments;
    private final AssessmentStateMapper assessmentMapper;
    private final AiAssessmentRunMapper runs;
    private final IHealthAssessmentReportService reports;
    private final AiPrivateFileService files;
    private final HealthAssessmentPythonClient python;
    private final ObjectMapper json;
    private final TransactionTemplate transaction;
    // OSS、PDFBox 与数据库是阻塞操作。独立有界池避免占用 Netty 事件循环。
    private final Scheduler blocking = Schedulers.newBoundedElastic(4, 16, "health-assessment");

    public HealthAssessmentRunService(HealthAssessmentServiceImpl assessments,
            AssessmentStateMapper assessmentMapper, AiAssessmentRunMapper runs,
            IHealthAssessmentReportService reports, AiPrivateFileService files,
            HealthAssessmentPythonClient python, ObjectMapper json, PlatformTransactionManager manager) {
        this.assessments = assessments;
        this.assessmentMapper = assessmentMapper;
        this.runs = runs;
        this.reports = reports;
        this.files = files;
        this.python = python;
        this.json = json;
        this.transaction = new TransactionTemplate(manager);
    }

    @PreDestroy
    void close() {
        blocking.dispose();
    }

    /** 先提交表单和幂等键，随后启动与 HTTP 等待生命周期独立的计算。 */
    public CompletableFuture<Long> submit(AssessmentSubmission dto) {
        Long actor = SecurityUtils.getUserId();
        String assessor = SecurityUtils.getUsername();
        String requestId = checkedRequest(dto.getRequestId());
        Map<String, Object> modelInput = modelInput(dto);
        ObjectNode data = json.valueToTree(dto);
        data.remove(List.of("requestId", "id"));
        String hash = AiPrivateFileService.sha256(data.toString().getBytes(StandardCharsets.UTF_8));

        Claim claim;
        try {
            claim = Objects.requireNonNull(transaction.execute(status -> prepare(dto, actor, requestId, hash)));
        } catch (DuplicateKeyException | ServiceException race) {
            AiAssessmentRun existing = find(actor, requestId);
            if (existing == null) {
                throw race;
            }
            return existingResult(existing, dto.getId(), hash);
        } catch (HealthAssessmentPythonClient.AssessmentFailure ex) {
            throw ex.asServiceException();
        }
        AiAssessmentRun run = claim.run();
        if (claim.file() == null) {
            return existingResult(run, dto.getId(), hash);
        }

        modelInput.put("schemaVersion", 1);
        modelInput.put("requestId", requestId);
        modelInput.put("runId", run.getRunId());
        modelInput.put("assessmentId", run.getAssessmentId().toString());
        modelInput.put("inputRevision", run.getInputRevision().toString());

        return Mono.fromCallable(() -> AssessmentReportDocument.read(files, claim.file(), dto.getBasicInfo()))
                .subscribeOn(blocking)
                .flatMap(text -> {
                    if (run.getDeadlineAt() <= System.currentTimeMillis()) {
                        return Mono.error(failure("TIMEOUT"));
                    }
                    modelInput.put("medicalReportText", text);
                    return python.assess(run, modelInput);
                })
                .timeout(Duration.ofMillis(Math.max(1, run.getDeadlineAt() - System.currentTimeMillis())))
                .map(response -> AssessmentReportResult.toReport(response, run, assessor, modelInput))
                .publishOn(blocking)
                .map(report -> publish(run, report))
                .onErrorResume(error -> {
                    String code = failureCode(error);
                    return Mono.fromRunnable(() -> fail(run, code))
                            .subscribeOn(Schedulers.boundedElastic())
                            .then(Mono.error(failure(code).asServiceException()));
                })
                .toFuture();
    }

    private Claim prepare(ElderAssessmentDto dto, Long actor, String requestId, String hash) {
        AiAssessmentRun existing = find(actor, requestId);
        if (existing != null) {
            return new Claim(existing, null);
        }
        AssessmentState current = dto.getId() == null ? null : assessments.lockOwned(dto.getId(), actor);
        if (current != null && Integer.valueOf(1).equals(current.getEvaluationProgress())) {
            AiAssessmentRun completed = runs.selectOne(Wrappers.<AiAssessmentRun>lambdaQuery()
                    .eq(AiAssessmentRun::getAssessmentId, current.getId())
                    .eq(AiAssessmentRun::getActorUserId, actor)
                    .eq(AiAssessmentRun::getInputRevision, current.getInputRevision())
                    .eq(AiAssessmentRun::getInputHash, hash)
                    .eq(AiAssessmentRun::getStatus, "completed")
                    .last("limit 1"));
            if (completed != null) {
                AiAssessmentRun result = run(actor, requestId, hash, current, completed.getDeadlineAt());
                result.setStatus("completed");
                result.setFinishedAt(completed.getFinishedAt());
                runs.insert(result);
                return new Claim(result, null);
            }
        }
        if (current != null) {
            assessments.requireEditing(current);
        }
        String fileId = dto.getHealthAssessmentDto().getRecent30Days().getMedicalReport();
        AiPrivateFileService.requireFileId(fileId);
        long deadline = python.deadlineAt();
        AssessmentState saved = assessments.saveForm(dto, actor, current);
        AiPrivateFile file = files.bind(fileId, AiPrivateFileService.Purpose.HEALTH_REPORT, actor, saved.getId());
        AiAssessmentRun run = run(actor, requestId, hash, saved, deadline);
        runs.insert(run);
        assessmentMapper.update(null, Wrappers.<AssessmentState>lambdaUpdate()
                .eq(AssessmentState::getId, saved.getId()).set(AssessmentState::getActiveRunId, run.getRunId()));
        return new Claim(run, file);
    }

    private AiAssessmentRun run(Long actor, String requestId, String hash, AssessmentState row, long deadline) {
        AiAssessmentRun run = new AiAssessmentRun();
        run.setRunId(java.util.UUID.randomUUID().toString());
        run.setTraceId(java.util.UUID.randomUUID().toString());
        run.setActorUserId(actor);
        run.setRequestId(requestId);
        run.setInputHash(hash);
        run.setAssessmentId(row.getId());
        run.setInputRevision(row.getInputRevision());
        run.setStatus("running");
        run.setDeadlineAt(deadline);
        run.setPromptVersion("health-assessment-v1");
        run.setResultVersion(1);
        return run;
    }

    /** 只有当前版本的活动运行可以在同一事务内写报告及完成状态。 */
    private Long publish(AiAssessmentRun run, HealthAssessmentReport report) {
        return transaction.execute(status -> {
            AssessmentState row = assessmentMapper.selectForUpdate(run.getAssessmentId());
            if (!isActive(row, run)) {
                throw failure(row == null ? "DELETED" : "CANCELLED");
            }
            if (run.getDeadlineAt() <= System.currentTimeMillis()) {
                throw failure("TIMEOUT");
            }
            if (!reports.save(report)) {
                throw new ServiceException("评估报告保存失败");
            }
            assessmentMapper.update(null, Wrappers.<AssessmentState>lambdaUpdate()
                    .eq(AssessmentState::getId, row.getId())
                    .set(AssessmentState::getEvaluationProgress, 1)
                    .set(AssessmentState::getCoreSuggestion, report.getCoreSuggestion()));
            assessments.terminateActive(row, "completed", null);
            return row.getId();
        });
    }

    private void fail(AiAssessmentRun run, String code) {
        transaction.executeWithoutResult(status -> {
            AssessmentState row = assessmentMapper.selectForUpdate(run.getAssessmentId());
            if (isActive(row, run)) {
                assessments.terminateActive(row, "failed", code);
            }
        });
    }

    private boolean isActive(AssessmentState row, AiAssessmentRun run) {
        return row != null && Integer.valueOf(0).equals(row.getEvaluationProgress())
                && run.getRunId().equals(row.getActiveRunId()) && run.getInputRevision().equals(row.getInputRevision());
    }

    /** 同一操作者只可查询自己的请求键。崩溃遗留的活动运行在到期后表现为失败。 */
    public AssessmentRunView status(String requestId) {
        AiAssessmentRun run = find(SecurityUtils.getUserId(), checkedRequest(requestId));
        if (run == null) {
            return new AssessmentRunView(null, null, "not_found", null, "暂无此评估请求");
        }
        String state = run.getStatus();
        String code = run.getErrorCode();
        if ("running".equals(state) && run.getDeadlineAt() <= System.currentTimeMillis()) {
            fail(run, "TIMEOUT");
            run = runs.selectById(run.getRunId());
            state = run.getStatus();
            code = run.getErrorCode();
        }
        return new AssessmentRunView(run.getRunId(), run.getAssessmentId().toString(), state, code,
                code == null ? null : message(code));
    }

    private AiAssessmentRun find(Long actor, String requestId) {
        return runs.selectOne(Wrappers.<AiAssessmentRun>lambdaQuery()
                .eq(AiAssessmentRun::getActorUserId, actor).eq(AiAssessmentRun::getRequestId, requestId));
    }

    private CompletableFuture<Long> existingResult(AiAssessmentRun run, Long requested, String hash) {
        if (!hash.equals(run.getInputHash()) || (requested != null && !requested.equals(run.getAssessmentId()))) {
            throw new ServiceException("请求键已绑定其他评估输入", 409);
        }
        if ("completed".equals(run.getStatus())) {
            HealthAssessmentServiceImpl.requireOwned(assessments.getById(run.getAssessmentId()), run.getActorUserId());
            return CompletableFuture.completedFuture(run.getAssessmentId());
        }
        throw new ServiceException(run.getErrorCode() == null
                ? "请查询原评估运行" : message(run.getErrorCode()), 409);
    }

    private String checkedRequest(String requestId) {
        if (requestId == null || !requestId.matches("[A-Za-z0-9][A-Za-z0-9_-]{0,127}")) {
            throw new ServiceException("评估请求缺少有效的请求键", 400);
        }
        return requestId;
    }

    private String failureCode(Throwable error) {
        if (error instanceof HealthAssessmentPythonClient.AssessmentFailure failure) {
            return failure.code();
        }
        if (error instanceof TimeoutException) {
            return "TIMEOUT";
        }
        return error instanceof RejectedExecutionException ? "CAPABILITY_UNAVAILABLE" : "INTERNAL";
    }

    private Map<String, Object> modelInput(ElderAssessmentDto dto) {
        try {
            Objects.requireNonNull(dto.getBasicInfo());
            var health = dto.getHealthAssessmentDto();
            var facts = health.getRecent30Days();
            var diseases = health.getDiseaseDiagnosis();
            Integer clock = dto.getMentalState().getClockDrawingTest().getResult();
            if (clock == null || clock < 0 || clock > 2) {
                throw new IllegalArgumentException();
            }
            Map<String, Object> input = new HashMap<>();
            input.put("ability", Map.of(
                    "dailyLivingLevel", level(dto.getDailyLivingActivities().getAbilityRating()),
                    "mentalStateLevel", level(dto.getMentalState().getAbilityRating()),
                    "perceptionCommunicationLevel", level(dto.getPerceptionAndCommunication().getAbilityRating()),
                    "socialParticipationLevel", level(dto.getSocialParticipation().getAbilityRating())));
            input.put("recent30Days", Map.of("fall", count(facts.getFall()), "choking", count(facts.getChoking()),
                    "suicideAttempt", count(facts.getSuicideAttempt()), "lost", count(facts.getLost()),
                    "coma", count(facts.getComa())));
            input.put("diseaseDiagnosis", Map.of("dementia", present(diseases.getDementia()),
                    "mentalIllness", present(diseases.getMentalIllness())));
            input.put("clockDrawingIndicatesImpairment", clock == 2);
            return input;
        } catch (NullPointerException | IllegalArgumentException ex) {
            throw new ServiceException("请填写完整的评估表单和有效的评估等级", 400);
        }
    }

    private int level(String name) {
        return switch (name) {
            case "能力完好" -> 0;
            case "轻度受损" -> 1;
            case "中度受损" -> 2;
            case "重度受损" -> 3;
            default -> throw new IllegalArgumentException();
        };
    }

    private int count(Integer value) {
        if (value == null || value < 0) {
            throw new IllegalArgumentException();
        }
        return value;
    }

    private boolean present(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException();
        }
        // 既有表单直接提交痴呆程度或精神疾病名称，只有“无”表示未诊断。
        return !"无".equals(value);
    }

    private record Claim(AiAssessmentRun run, AiPrivateFile file) {}
}
