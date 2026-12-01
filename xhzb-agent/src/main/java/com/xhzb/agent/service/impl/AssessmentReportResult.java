package com.xhzb.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.xhzb.agent.domain.AiAssessmentRun;
import com.xhzb.nursing.domain.HealthAssessmentReport;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.xhzb.agent.service.impl.HealthAssessmentPythonClient.failure;

/** 验证完整的 Python 结果，再按 Java 既有规则生成报告。 */
final class AssessmentReportResult {
    private static final Set<String> ABILITY = Set.of("能力完好", "轻度失能", "中度失能", "重度失能");
    private static final Set<String> RISK = Set.of("健康", "提示", "风险", "危险", "严重危险");
    private static final List<String> SYSTEMS = List.of("breathingSystem", "digestiveSystem", "endocrineSystem",
            "immuneSystem", "circulatorySystem", "urinarySystem", "motionSystem", "senseSystem");
    private static final List<String> ABNORMAL_FIELDS = List.of("conclusion", "examinationItem", "result",
            "referenceValue", "unit", "interpret", "advice");

    private AssessmentReportResult() {
    }

    static HealthAssessmentReport toReport(JsonNode response, AiAssessmentRun run, String assessor,
            Map<String, Object> input) {
        JsonNode data = response.path("data");
        require(response.path("ok").isBoolean() && response.path("ok").booleanValue());
        require(run.getTraceId().equals(response.path("traceId").textValue()));
        require(data.path("schemaVersion").isIntegralNumber() && data.path("schemaVersion").intValue() == 1);
        require(run.getRunId().equals(data.path("runId").textValue())
                && run.getAssessmentId().toString().equals(data.path("assessmentId").textValue())
                && run.getInputRevision().toString().equals(data.path("inputRevision").textValue()));

        JsonNode ability = data.path("ability");
        String preLevel = text(ability, "preLevel");
        String finalLevel = text(ability, "finalLevel");
        require(ABILITY.contains(preLevel) && ABILITY.contains(finalLevel));
        String reason = text(ability, "reason");
        JsonNode medical = data.path("medicalReport");
        double score = score(medical.path("healthScore"));
        String risk = text(medical, "riskLevel");
        String summary = text(medical, "summarize");
        require(RISK.contains(risk) && !summary.isBlank());
        JsonNode abnormal = medical.path("abnormalData");
        require(abnormal.isArray());
        for (JsonNode item : abnormal) {
            require(item.isObject() && item.size() == ABNORMAL_FIELDS.size());
            ABNORMAL_FIELDS.forEach(field -> text(item, field));
        }
        JsonNode systems = medical.path("systemScore");
        require(systems.isObject() && systems.size() == SYSTEMS.size());
        for (String field : SYSTEMS) {
            require(systems.path(field).isIntegralNumber());
            score(systems.path(field));
        }
        // 数据库的 TEXT 以字节计数，八项系统分沿用原列长度。
        for (String value : List.of(reason, summary, abnormal.toString())) {
            require(value.getBytes(StandardCharsets.UTF_8).length <= 65_535);
        }
        require(systems.toString().length() <= 255);

        Map<?, ?> levels = (Map<?, ?>) input.get("ability");
        HealthAssessmentReport report = new HealthAssessmentReport();
        report.setHealthAssessmentId(run.getAssessmentId().toString());
        report.setAssessmentTime(LocalDateTime.now());
        report.setAssessorName(assessor);
        report.setCreateBy(run.getActorUserId().toString());
        report.setDailyActivityLevel(levels.get("dailyLivingLevel").toString());
        report.setMentalStatusLevel(levels.get("mentalStateLevel").toString());
        report.setPerceptionCommunicationLevel(levels.get("perceptionCommunicationLevel").toString());
        report.setSocialParticipationLevel(levels.get("socialParticipationLevel").toString());
        report.setInitialAbilityLevel(preLevel);
        report.setFinalAbilityLevel(finalLevel);
        report.setLevelChangeReason(reason);
        report.setHealthScore(Double.toString(score));
        report.setRiskLevel(risk);
        report.setReportSummary(summary);
        report.setAbnormalAnalysis(abnormal.toString());
        report.setSystemScore(systems.toString());
        report.setCoreSuggestion(score >= 60 ? 1 : 0);
        report.setRecommendedCareLevel(careLevel(score));
        report.setCheckInStatus(0);
        return report;
    }

    /** 模型提供健康分，入住和护理等级按 Java 既有阈值判定。 */
    static String careLevel(double score) {
        if (score >= 90) {
            return "三级护理";
        }
        if (score >= 80) {
            return "二级护理";
        }
        if (score >= 70) {
            return "一级护理";
        }
        return score >= 60 ? "特级护理" : "不建议入住";
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node.path(field);
        require(value.isTextual());
        return value.textValue();
    }

    private static double score(JsonNode node) {
        double value = node.doubleValue();
        require(node.isNumber() && Double.isFinite(value) && value >= 0 && value <= 100);
        return value;
    }

    private static void require(boolean condition) {
        if (!condition) {
            throw failure("UPSTREAM_INVALID_RESULT");
        }
    }
}
