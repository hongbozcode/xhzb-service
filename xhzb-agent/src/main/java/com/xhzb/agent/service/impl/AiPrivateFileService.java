package com.xhzb.agent.service.impl;

import com.xhzb.common.exception.ServiceException;
import com.xhzb.common.utils.SecurityUtils;
import com.xhzb.agent.domain.AiPrivateFile;
import com.xhzb.agent.mapper.AiPrivateFileMapper;
import com.xhzb.agent.mapper.AssessmentStateMapper;
import com.xhzb.agent.client.AiPrivateObjectStorage;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.io.MemoryUsageSetting;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.LocalDateTime;
import java.util.HexFormat;
import java.util.Objects;
import java.util.UUID;

/** 控制暂存、用途绑定和读取，对外只返回文件 ID。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class AiPrivateFileService {
    public static final int MAX_BYTES = 10 * 1024 * 1024;
    public static final int MAX_PAGES = 100;
    public enum Purpose { HEALTH_REPORT, KNOWLEDGE_SOURCE }

    private final AiPrivateFileMapper files;
    private final AssessmentStateMapper assessments;
    private final AiPrivateObjectStorage storage;
    @Value("${xhzb.ai.knowledge.max-upload-bytes:10485760}")
    private int knowledgeMaxBytes = MAX_BYTES;

    public String upload(Purpose purpose, MultipartFile upload) {
        Long user = SecurityUtils.getUserId();
        int limit = purpose == Purpose.KNOWLEDGE_SOURCE ? knowledgeMaxBytes : MAX_BYTES;
        if (limit < 1 || limit > MAX_BYTES) {
            throw new ServiceException("知识文件上传上限配置无效", 503);
        }
        if (upload.isEmpty() || upload.getSize() > limit) {
            String message = purpose == Purpose.KNOWLEDGE_SOURCE
                    ? "PDF 文件大小须在 " + limit + " 字节以内" : "请上传 10 MB 以内的 PDF";
            throw new ServiceException(message, 400);
        }
        byte[] bytes;
        try (InputStream source = upload.getInputStream()) {
            bytes = source.readNBytes(limit + 1);
            if (bytes.length > limit || bytes.length < 8
                    || !"%PDF-".equals(new String(bytes, 0, 5, StandardCharsets.US_ASCII))) {
                throw new ServiceException("文件不是有效的 PDF", 400);
            }
            try (PDDocument pdf = openPdf(bytes)) {
                if (pdf.getNumberOfPages() < 1 || pdf.getNumberOfPages() > MAX_PAGES || pdf.isEncrypted()) {
                    throw new ServiceException("PDF 须为未加密且不超过 100 页的文件", 400);
                }
            }
        } catch (IOException ex) {
            throw new ServiceException("无法解析 PDF 或文件已加密", 400);
        }
        AiPrivateFile file = new AiPrivateFile();
        file.setId(UUID.randomUUID().toString());
        file.setPurpose(purpose.name());
        file.setOwnerUserId(user);
        file.setObjectKey("ai/" + purpose.name() + "/" + file.getId() + ".pdf");
        file.setSha256(sha256(bytes));
        file.setByteSize(bytes.length);
        file.setExpiresAt(LocalDateTime.now().plusHours(24));
        storage.putPdf(file.getObjectKey(), bytes);
        // 对象先写入私有存储，登记完成后才交给浏览器。提交结果未知时保留对象供对账。
        if (files.insert(file) != 1) {
            discardUnregistered(file);
            throw new ServiceException("私有文件登记失败", 503);
        }
        return file.getId();
    }

    private void discardUnregistered(AiPrivateFile file) {
        try {
            storage.discard(file.getObjectKey());
        } catch (RuntimeException ex) {
            log.warn("私有文件清理待处理 fileId={}", file.getId());
        }
    }

    /** 在业务记录的短事务内锁定并绑定文件，重复绑定同一记录时保持幂等。 */
    public AiPrivateFile bind(String fileId, Purpose purpose, Long actor, Long recordId) {
        AiPrivateFile file = files.selectForUpdate(requireFileId(fileId));
        if (file == null || !purpose.name().equals(file.getPurpose())) {
            throw unavailable();
        }
        if (Objects.equals(file.getBoundId(), recordId)) {
            return file;
        }
        if (file.getBoundId() != null || !actor.equals(file.getOwnerUserId())
                || !file.getExpiresAt().isAfter(LocalDateTime.now())) {
            throw unavailable();
        }
        file.setBoundId(recordId);
        files.updateById(file);
        return file;
    }

    /** 预览已绑定的体检报告时重新检查评估归属和当前文件引用。 */
    public byte[] preview(Purpose purpose, String fileId) {
        Long actor = SecurityUtils.getUserId();
        AiPrivateFile file = files.selectById(requireFileId(fileId));
        if (file == null || !purpose.name().equals(file.getPurpose())) {
            throw unavailable();
        }
        if (file.getBoundId() == null) {
            if (!actor.equals(file.getOwnerUserId()) || !file.getExpiresAt().isAfter(LocalDateTime.now())) {
                throw unavailable();
            }
        } else if (purpose != Purpose.HEALTH_REPORT
                || assessments.countCurrentReportReference(file.getBoundId(), fileId, actor,
                        SecurityUtils.isAdmin(actor)) != 1) {
            throw unavailable();
        }
        return readVerified(file);
    }

    /** 调用者需已在事务内授权并固定文件引用，不在工作线程读取用户凭据。 */
    public byte[] readVerified(AiPrivateFile file) {
        if (file.getByteSize() < 1 || file.getByteSize() > MAX_BYTES) {
            throw unavailable();
        }
        byte[] bytes = storage.read(file.getObjectKey(), file.getByteSize());
        if (!file.getSha256().equals(sha256(bytes))) {
            throw new ServiceException("私有文件校验未通过", 502);
        }
        return bytes;
    }

    public static PDDocument openPdf(byte[] bytes) throws IOException {
        return PDDocument.load(new ByteArrayInputStream(bytes),
                MemoryUsageSetting.setupMixed(16L * 1024 * 1024, 64L * 1024 * 1024));
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 不可用", ex);
        }
    }

    public static String requireFileId(String fileId) {
        if (fileId == null || !fileId.matches("[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}")) {
            throw unavailable();
        }
        return fileId;
    }

    private static ServiceException unavailable() {
        return new ServiceException("文件不存在、已失效或当前用途不可用", 404);
    }
}
