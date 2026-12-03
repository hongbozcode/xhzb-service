package com.xhzb.agent.service.impl;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.xhzb.agent.domain.AiChatRun;
import com.xhzb.agent.domain.dto.KnowledgeRequests;
import com.xhzb.agent.mapper.AiChatMapper;
import com.xhzb.agent.mapper.KnowledgeLifecycleMapper;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.framework.web.service.SysPermissionService;
import com.xhzb.nursing.domain.KnowledgeBase;
import com.xhzb.system.service.ISysUserService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

/** Java 是知识范围和发布状态的权威，历史可见性与在线召回分别校验。 */
@Service
public class KnowledgeAccessService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final List<String> LOCATORS = List.of("knowledgeId", "sourceVersion", "buildId", "chunkId");
    private static final List<String> CITATION_FIELDS = List.of("citationId", "knowledgeId", "sourceVersion",
            "buildId", "chunkId", "title", "page", "excerpt");

    private final KnowledgeLifecycleMapper mapper;
    private final AiChatMapper chats;
    private final ISysUserService users;
    private final SysPermissionService permissions;
    private final String token;

    public KnowledgeAccessService(KnowledgeLifecycleMapper mapper, AiChatMapper chats, ISysUserService users,
                                  SysPermissionService permissions,
                                  @Value("${xhzb.ai.knowledge.retrieval-token:${XHZB_API_RETRIEVAL_TOKEN:}}") String token) {
        this.mapper = mapper;
        this.chats = chats;
        this.users = users;
        this.permissions = permissions;
        this.token = token;
    }

    public boolean enabled() {
        return token.length() >= 32 && token.length() <= 256 && token.matches("[A-Za-z0-9._~+/-]+=*");
    }

    public boolean callerMatches(String presented) {
        return enabled() && presented != null && MessageDigest.isEqual(bytes(token), bytes(presented));
    }

    /** 重新加载角色及菜单权限，使会话令牌缓存中的旧权限无法授权已撤回的资料。 */
    public boolean canAccess(long actor) {
        var user = users.selectUserById(actor);
        if (user == null || !"0".equals(user.getStatus()) || !"0".equals(user.getDelFlag())) {
            return false;
        }
        Set<String> grants = permissions.getMenuPermission(user);
        return grants.contains("*:*:*") || grants.contains("nursing:knowledgeBase:list")
                || grants.contains("nursing:knowledgeBase:query");
    }

    public List<KnowledgeRequests.Candidate> authorize(long actor, KnowledgeRequests.Candidates request) {
        requireRunning(actor, request.getRunId());
        if (request.getCandidates().isEmpty() || !canAccess(actor)) {
            return List.of();
        }
        List<Long> ids = request.getCandidates().stream().map(c -> positive(c.getKnowledgeId())).distinct().toList();
        Map<Long, KnowledgeBase> visible = mapper.visibleDocuments(ids).stream()
                .collect(Collectors.toMap(KnowledgeBase::getId, Function.identity()));
        return request.getCandidates().stream().filter(c -> current(visible.get(positive(c.getKnowledgeId())),
                c.getSourceVersion(), c.getBuildId())).distinct().toList();
    }

    /** 只给最终准备送入模型的证据签发短期、运行绑定的收据。 */
    public List<ObjectNode> attest(long actor, KnowledgeRequests.EvidenceBatch request) {
        requireRunning(actor, request.getRunId());
        if (request.getEvidence().isEmpty() || !canAccess(actor)) {
            return List.of();
        }
        List<Long> ids = request.getEvidence().stream().map(e -> positive(e.getCandidate().getKnowledgeId())).distinct().toList();
        Map<Long, KnowledgeBase> visible = mapper.visibleDocuments(ids).stream()
                .collect(Collectors.toMap(KnowledgeBase::getId, Function.identity()));
        List<ObjectNode> receipts = new ArrayList<>();
        for (KnowledgeRequests.Evidence evidence : request.getEvidence()) {
            var candidate = evidence.getCandidate();
            var document = visible.get(positive(candidate.getKnowledgeId()));
            if (!current(document, candidate.getSourceVersion(), candidate.getBuildId())) {
                continue;
            }
            ObjectNode data = JsonNodeFactory.instance.objectNode()
                    .put("citationId", evidence.getCitationId())
                    .put("knowledgeId", candidate.getKnowledgeId()).put("sourceVersion", candidate.getSourceVersion())
                    .put("buildId", candidate.getBuildId()).put("chunkId", candidate.getChunkId())
                    .put("page", evidence.getPage()).put("title", document.getTitle()).put("excerpt", evidence.getExcerpt());
            receipts.add(data.put("receipt", sign(actor, request.getRunId(), data)));
        }
        return receipts;
    }

    public ObjectNode verifyCitation(AiChatRun run, JsonNode data) {
        String id = data.path("citationId").asText();
        String receipt = data.path("receipt").asText();
        if (!enabled() || !id.matches(KnowledgeRequests.UUID) || !receipt.matches(KnowledgeRequests.SHA256)
                || !data.path("page").isInt() || data.path("page").asInt() < 1
                || data.path("page").asInt() > AiPrivateFileService.MAX_PAGES
                || data.path("title").asText().isBlank() || data.path("title").asText().length() > 255
                || data.path("excerpt").asText().isBlank() || data.path("excerpt").asText().length() > 500
                || !LOCATORS.stream().allMatch(field -> data.path(field).isTextual())
                || !data.path("title").isTextual() || !data.path("excerpt").isTextual()
                || !MessageDigest.isEqual(bytes(receipt), bytes(sign(run.getOwnerUserId(), run.getRunId(), data)))
                || !canAccess(run.getOwnerUserId())) {
            return null;
        }
        var doc = mapper.document(positive(data.path("knowledgeId").asText()));
        if (!current(doc, data.path("sourceVersion").asText(), data.path("buildId").asText())) {
            return null;
        }
        ObjectNode publicData = JsonNodeFactory.instance.objectNode();
        CITATION_FIELDS.stream().filter(field -> !"chunkId".equals(field))
                .forEach(field -> publicData.set(field, data.get(field)));
        return publicData;
    }

    /** 历史以曾发布构建和未撤销的原文为依据，可访问被替换但仍在保留期内的旧版。 */
    public boolean dependenciesVisible(long actor, JsonNode dependencies) {
        if (!dependencies.isArray() || dependencies.size() > 128) {
            return false;
        }
        if (dependencies.isEmpty()) {
            return true;
        }
        if (!canAccess(actor)) {
            return false;
        }
        for (JsonNode dependency : dependencies) {
            try {
                if (!dependency.isObject() || !dependency.path("buildId").asText().matches(KnowledgeRequests.UUID)) {
                    return false;
                }
                positive(dependency.path("knowledgeId").asText());
                positive(dependency.path("sourceVersion").asText());
            } catch (ServiceException invalid) {
                return false;
            }
        }
        return mapper.countAccessibleBuilds(dependencies.toString(), System.currentTimeMillis()) == dependencies.size();
    }

    private void requireRunning(long actor, String runId) {
        AiChatRun run = chats.findRun(runId);
        if (run == null || run.getOwnerUserId() != actor
                || !chats.active(run.getChatId(), actor, runId, System.currentTimeMillis())) {
            throw new ServiceException("客服运行已失效", 409);
        }
    }

    private static boolean current(KnowledgeBase document, String version, String build) {
        return document != null && Integer.valueOf(1).equals(document.getStatus())
                && Objects.equals(Objects.toString(document.getActiveSourceVersion(), null), version)
                && build.equals(document.getActiveBuildId());
    }

    private static long positive(String input) {
        try {
            long result = Long.parseLong(input);
            if (result > 0) {
                return result;
            }
        } catch (NumberFormatException ignored) {
            // 数字 ID 使用字符串传输，越过 MySQL BIGINT 范围时视为契约错误。
        }
        throw new ServiceException("来源标识无效", 400);
    }

    private String sign(long actor, String runId, JsonNode data) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(bytes(token), "HmacSHA256"));
            var fields = JSON.createArrayNode().add(actor).add(runId);
            CITATION_FIELDS.forEach(field -> fields.add(data.path(field)));
            return HexFormat.of().formatHex(mac.doFinal(JSON.writeValueAsBytes(fields)));
        } catch (GeneralSecurityException | JsonProcessingException ex) {
            throw new IllegalStateException("无法签发知识引用", ex);
        }
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
