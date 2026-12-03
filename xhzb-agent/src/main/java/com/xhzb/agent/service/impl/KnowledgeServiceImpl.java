package com.xhzb.agent.service.impl;

import com.xhzb.agent.client.AiPrivateObjectStorage;
import com.xhzb.agent.domain.AiPrivateFile;
import com.xhzb.agent.domain.KnowledgeFileVersion;
import com.xhzb.agent.domain.dto.KnowledgeRequests;
import com.xhzb.agent.mapper.AiPrivateFileMapper;
import com.xhzb.agent.mapper.KnowledgeLifecycleMapper;
import com.xhzb.agent.service.IKnowledgeService;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.nursing.domain.KnowledgeBase;
import com.xhzb.nursing.mapper.KnowledgeBaseMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** 文件版本只在保存时递增，活动构建独立切换。 */
@Service
@RequiredArgsConstructor
@Slf4j
public class KnowledgeServiceImpl implements IKnowledgeService {
    private final KnowledgeBaseMapper documents;
    private final KnowledgeLifecycleMapper mapper;
    private final AiPrivateFileMapper files;
    private final AiPrivateFileService privateFiles;
    private final AiPrivateObjectStorage storage;
    private final KnowledgeQueueService queue;

    @Override
    public List<KnowledgeBase> list(KnowledgeBase filter) {
        return documents.selectKnowledgeBaseList(filter);
    }

    @Override
    public KnowledgeBase detail(long id) {
        return KnowledgeQueueService.requireDocument(documents.selectKnowledgeBaseById(id));
    }

    /** 绑定、版本登记、旧任务作废同事务提交；保留仍为活动构建提供原文的文件。 */
    @Override
    @Transactional
    public long save(KnowledgeRequests.Edit input, boolean create, long actor) {
        KnowledgeBase document;
        if (create) {
            if (input.getId() != null || input.getUploadId() == null || input.getStatus() == null || input.getCategory() == null
                    || input.getTitle() == null || input.getTitle().isBlank()) {
                throw new ServiceException("请填写标题、分类、启用状态并上传 PDF", 400);
            }
            document = new KnowledgeBase();
            document.setCreateBy(Long.toString(actor));
            document.setPriority("3");
        } else {
            if (input.getId() == null || input.getId() <= 0) {
                throw new ServiceException("请指定知识记录", 400);
            }
            document = KnowledgeQueueService.requireDocument(mapper.lockDocument(input.getId()));
        }
        applyMetadata(input, document, actor);
        if (create) {
            mapper.insertDocument(document);
        }
        if (input.getUploadId() != null) {
            bindVersion(document, input.getUploadId(), actor);
        }
        mapper.saveDocument(document);
        return document.getId();
    }

    private static void applyMetadata(KnowledgeRequests.Edit input, KnowledgeBase document, long actor) {
        if (input.getTitle() != null) {
            if (input.getTitle().isBlank()) {
                throw new ServiceException("知识标题不能为空", 400);
            }
            document.setTitle(input.getTitle().strip());
        }
        if (input.getCategory() != null) {
            document.setCategory(input.getCategory().toString());
        }
        if (input.getTags() != null) {
            document.setTags(input.getTags());
        }
        if (input.getStatus() != null) {
            document.setStatus(input.getStatus());
        }
        if (input.getPriority() != null) {
            document.setPriority(input.getPriority().toString());
        }
        if (input.getRemark() != null) {
            document.setRemark(input.getRemark());
        }
        document.setUpdateBy(Long.toString(actor));
    }

    private void bindVersion(KnowledgeBase document, String fileId, long actor) {
        long id = document.getId();
        AiPrivateFile file = privateFiles.bind(fileId, AiPrivateFileService.Purpose.KNOWLEDGE_SOURCE, actor, id);
        KnowledgeFileVersion existing = mapper.versionByFile(file.getId());
        Long previous = document.getSourceVersion();
        if (existing != null) {
            if (Objects.equals(previous, existing.getSourceVersion()) && existing.getKnowledgeId() == id) {
                return;
            }
            throw new ServiceException("请重新上传需要替换的 PDF", 409);
        }
        long now = System.currentTimeMillis();
        queue.invalidate(document, now);
        if (previous != null && !previous.equals(document.getActiveSourceVersion())) {
            mapper.retireVersion(id, previous, queue.retireAt(now));
        }
        KnowledgeFileVersion version = new KnowledgeFileVersion();
        version.setKnowledgeId(id);
        version.setSourceVersion(previous == null ? 1L : previous + 1);
        version.setFileId(file.getId());
        mapper.insertVersion(version);
        document.setSourceVersion(version.getSourceVersion());
        document.setCurrentJobId(null);
        document.setNewFile(true);
    }

    /** 单条、批量按同一规则撤掉可见性。按 ID 顺序取锁以避免两个批量请求死锁。 */
    @Override
    @Transactional
    public void delete(Long[] ids) {
        if (ids.length == 0 || ids.length > 100 || Arrays.stream(ids).anyMatch(id -> id == null || id <= 0)) {
            throw new ServiceException("请选择 1 至 100 条知识记录", 400);
        }
        long now = System.currentTimeMillis();
        for (long id : Arrays.stream(ids).distinct().sorted().toList()) {
            KnowledgeBase document = mapper.lockDocument(id);
            if (document == null || document.getDeletedAt() != null) {
                continue;
            }
            queue.invalidate(document, now);
            String buildId = document.getActiveBuildId();
            mapper.hide(id, now);
            document.setActiveBuildId(null);
            queue.cleanup(document, buildId, now);
            mapper.retireDocument(id, queue.retireAt(now));
        }
    }

    /** 旧版原文仍用文档的当前开启状态鉴权，页码是 PDF 的物理页。 */
    @Override
    public byte[] source(long id, Long version, Integer page) {
        KnowledgeBase document = KnowledgeQueueService.requireDocument(mapper.document(id));
        Long selected = version == null ? document.getSourceVersion() : version;
        if (selected == null || !Integer.valueOf(1).equals(document.getStatus())) {
            throw unavailable();
        }
        KnowledgeFileVersion source = mapper.version(id, selected);
        if (source == null || source.getPurgedAt() != null
                || (source.getRetireAt() != null && source.getRetireAt() <= System.currentTimeMillis())) {
            throw unavailable();
        }
        byte[] data;
        if (source.getFileId() != null) {
            AiPrivateFile file = files.selectById(source.getFileId());
            if (file == null || !Objects.equals(file.getBoundId(), id)
                    || !AiPrivateFileService.Purpose.KNOWLEDGE_SOURCE.name().equals(file.getPurpose())) {
                throw unavailable();
            }
            data = privateFiles.readVerified(file);
        } else {
            // 过渡期仅通过已配置的 OSS SDK 读取旧桶，不向用户暴露历史 URL。
            data = storage.readLegacyPdf(source.getLegacyUrl(), AiPrivateFileService.MAX_BYTES);
        }
        if (page != null || source.getFileId() == null) {
            try (PDDocument pdf = AiPrivateFileService.openPdf(data)) {
                if (pdf.isEncrypted() || pdf.getNumberOfPages() == 0
                        || (page != null && (page < 1 || page > pdf.getNumberOfPages()))) {
                    throw unavailable();
                }
            } catch (IOException ex) {
                throw unavailable();
            }
        }
        // 读取对象期间可能发生禁用/删除，交付字节前再复核知识状态。
        KnowledgeBase latest = mapper.document(id);
        if (latest == null || !Integer.valueOf(1).equals(latest.getStatus())) {
            throw unavailable();
        }
        return data;
    }

    /** 退休时间一旦登记不会恢复。删除 OSS 成功后标记，重复执行可安全收敛。 */
    @Override
    public void purgeRetiredFiles() {
        long now = System.currentTimeMillis();
        for (KnowledgeFileVersion version : mapper.retiredFiles(now)) {
            try {
                AiPrivateFile file = files.selectById(version.getFileId());
                if (file != null) {
                    storage.purgePdf(file.getObjectKey());
                }
                mapper.markPurged(version.getFileId(), now);
            } catch (RuntimeException ex) {
                log.warn("知识原文清理待重试 knowledgeId={} sourceVersion={}", version.getKnowledgeId(), version.getSourceVersion());
            }
        }
    }

    private static ServiceException unavailable() {
        return new ServiceException("知识原文无权访问或已不可用", 404);
    }
}
