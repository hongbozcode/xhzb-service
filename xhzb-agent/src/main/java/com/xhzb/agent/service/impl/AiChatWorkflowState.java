package com.xhzb.agent.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.xhzb.common.enums.AiChatFailure;
import com.xhzb.common.exception.AiChatFailureException;

import java.util.Set;

/** 校验 Python 私有状态，兼容没有状态字段的旧版运行结果。 */
final class AiChatWorkflowState {
    private static final Set<String> WORKFLOWS = Set.of("knowledge", "nursing", "chitchat", "simple", "clarify", "human");
    private static final Set<String> RESOURCES = Set.of("plan", "level", "project");
    private static final Set<String> FIELDS = Set.of(
            "workflow", "chitchat_count", "resource", "name", "level_name", "candidate_ids", "page", "pending");

    private AiChatWorkflowState() {}

    static String validated(JsonNode state) {
        if (state.isMissingNode()) {
            return null;
        }
        if (!state.isObject() || !WORKFLOWS.contains(state.path("workflow").asText())
                || (state.has("resource") && !RESOURCES.contains(state.path("resource").asText()))
                || !within(state, "chitchat_count", 0, 3) || !within(state, "page", 1, 100)
                || !textWithin(state, "name", 1, 64) || !textWithin(state, "level_name", 1, 64)
                || !textWithin(state, "pending", 0, 200)) {
            throw invalid();
        }
        var fields = state.fieldNames();
        while (fields.hasNext()) {
            if (!FIELDS.contains(fields.next())) {
                throw invalid();
            }
        }
        JsonNode candidates = state.path("candidate_ids");
        if (!candidates.isMissingNode()) {
            if (!candidates.isArray() || candidates.size() > 10) {
                throw invalid();
            }
            for (JsonNode id : candidates) {
                if (!id.isIntegralNumber() || !id.canConvertToLong() || id.longValue() < 1) {
                    throw invalid();
                }
            }
        }
        return state.toString();
    }

    private static boolean within(JsonNode state, String field, int minimum, int maximum) {
        JsonNode value = state.path(field);
        return value.isMissingNode() || (value.isInt() && value.intValue() >= minimum && value.intValue() <= maximum);
    }

    private static boolean textWithin(JsonNode state, String field, int minimum, int maximum) {
        JsonNode value = state.path(field);
        if (value.isMissingNode()) {
            return true;
        }
        if (!value.isTextual()) {
            return false;
        }
        String text = value.textValue().strip();
        int length = text.codePointCount(0, text.length());
        return length >= minimum && length <= maximum;
    }

    private static AiChatFailureException invalid() {
        return new AiChatFailureException(AiChatFailure.UPSTREAM_PROTOCOL_ERROR);
    }
}
