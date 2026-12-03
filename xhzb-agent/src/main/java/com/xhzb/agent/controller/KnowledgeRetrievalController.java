package com.xhzb.agent.controller;

import com.xhzb.agent.domain.dto.KnowledgeRequests;
import com.xhzb.agent.service.impl.KnowledgeAccessService;
import com.xhzb.common.core.controller.BaseController;
import com.xhzb.common.exception.ServiceException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

/** 候选授权同时验证客服服务凭据、当前用户令牌及运行归属。 */
@RestController
@RequestMapping("/internal/ai/knowledge/retrieval")
@RequiredArgsConstructor
public class KnowledgeRetrievalController extends BaseController {
    private final KnowledgeAccessService access;

    @PostMapping("/authorize")
    public Map<String, Object> authorize(@RequestHeader("X-Retrieval-Token") String machine,
                                          @RequestHeader("X-Deadline-At") String deadline,
                                          @Valid @RequestBody KnowledgeRequests.Candidates request) {
        requireAuthorized(machine, deadline);
        return Map.of("ok", true, "data", access.authorize(getUserId(), request));
    }

    @PostMapping("/attest")
    public Map<String, Object> evidence(@RequestHeader("X-Retrieval-Token") String machine,
                                         @RequestHeader("X-Deadline-At") String deadline,
                                         @Valid @RequestBody KnowledgeRequests.EvidenceBatch request) {
        requireAuthorized(machine, deadline);
        return Map.of("ok", true, "data", access.attest(getUserId(), request));
    }

    private void requireAuthorized(String token, String deadline) {
        if (!access.callerMatches(token)) {
            throw new ServiceException("检索服务凭据无效", 403);
        }
        try {
            if (!Instant.parse(deadline).isAfter(Instant.now())) {
                throw new ServiceException("检索请求超过截止时间", 504);
            }
        } catch (DateTimeParseException ex) {
            throw new ServiceException("请求截止时间无效", 400);
        }
    }

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<Map<String, Object>> error(ServiceException ex) {
        return ResponseEntity.status(ex.getCode()).body(Map.of("ok", false));
    }
}
