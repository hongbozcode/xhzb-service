package com.xhzb.agent.controller;

import com.xhzb.agent.domain.dto.KnowledgeRequests;
import com.xhzb.agent.service.IKnowledgeService;
import com.xhzb.agent.service.impl.AiPrivateFileService;
import com.xhzb.agent.service.impl.KnowledgeAccessService;
import com.xhzb.agent.service.impl.KnowledgeQueueService;
import com.xhzb.common.annotation.Log;
import com.xhzb.common.core.controller.BaseController;
import com.xhzb.common.core.domain.AjaxResult;
import com.xhzb.common.core.page.TableDataInfo;
import com.xhzb.common.enums.BusinessType;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.common.utils.poi.ExcelUtil;
import com.xhzb.nursing.domain.KnowledgeBase;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/** 保留护理知识库的业务路由与既有菜单权限。 */
@RestController
@RequestMapping("/nursing/knowledgeBase")
@RequiredArgsConstructor
public class KnowledgeBaseController extends BaseController {
    private final IKnowledgeService knowledge;
    private final AiPrivateFileService files;
    private final KnowledgeQueueService queue;
    private final KnowledgeAccessService access;

    @PostMapping("/upload")
    @PreAuthorize("@ss.hasAnyPermi('nursing:knowledgeBase:add,nursing:knowledgeBase:edit')")
    public AjaxResult upload(@RequestParam("file") MultipartFile file) {
        String uploadId = files.upload(AiPrivateFileService.Purpose.KNOWLEDGE_SOURCE, file);
        String original = file.getOriginalFilename();
        String filename = original == null ? "" : org.springframework.util.StringUtils.getFilename(original.replace('\\', '/'));
        return success(Map.of("uploadId", uploadId, "filename", filename.isBlank() ? "knowledge.pdf" : filename,
                "sizeBytes", file.getSize()));
    }

    @GetMapping("/list")
    @PreAuthorize("@ss.hasPermi('nursing:knowledgeBase:list')")
    public TableDataInfo list(KnowledgeBase filter) {
        startPage();
        return getDataTable(knowledge.list(filter));
    }

    @PostMapping("/export")
    @PreAuthorize("@ss.hasPermi('nursing:knowledgeBase:export')")
    @Log(title = "知识库", businessType = BusinessType.EXPORT)
    public void export(HttpServletResponse response, KnowledgeBase filter) {
        new ExcelUtil<>(KnowledgeBase.class).exportExcel(response, knowledge.list(filter), "知识库数据");
    }

    @GetMapping("/{id}")
    @PreAuthorize("@ss.hasPermi('nursing:knowledgeBase:query')")
    public AjaxResult detail(@PathVariable long id) {
        return success(knowledge.detail(id));
    }

    @PostMapping
    @PreAuthorize("@ss.hasPermi('nursing:knowledgeBase:add')")
    @Log(title = "知识库", businessType = BusinessType.INSERT)
    public AjaxResult create(@Valid @RequestBody KnowledgeRequests.Edit input) {
        return success(Map.of("id", Long.toString(knowledge.save(input, true, getUserId()))));
    }

    @PutMapping
    @PreAuthorize("@ss.hasPermi('nursing:knowledgeBase:edit')")
    @Log(title = "知识库", businessType = BusinessType.UPDATE)
    public AjaxResult edit(@Valid @RequestBody KnowledgeRequests.Edit input) {
        return success(Map.of("id", Long.toString(knowledge.save(input, false, getUserId()))));
    }

    @PostMapping("/{id}/parse")
    @PreAuthorize("@ss.hasPermi('nursing:knowledgeBase:edit')")
    public ResponseEntity<AjaxResult> parse(@PathVariable long id, @Valid @RequestBody KnowledgeRequests.Parse input) {
        return ResponseEntity.accepted().body(success(queue.submit(id, input.getRequestId())));
    }

    @GetMapping("/{id}/parse-status")
    @PreAuthorize("@ss.hasAnyPermi('nursing:knowledgeBase:query,nursing:knowledgeBase:edit')")
    public AjaxResult status(@PathVariable long id) {
        return success(queue.status(id));
    }

    @GetMapping("/{id}/source")
    @PreAuthorize("@ss.hasAnyPermi('nursing:knowledgeBase:query,nursing:knowledgeBase:list')")
    public ResponseEntity<byte[]> source(@PathVariable long id, @RequestParam(required = false) Long sourceVersion,
                                         @RequestParam(required = false) Integer page) {
        if (!access.canAccess(getUserId())) {
            throw new ServiceException("知识原文无权访问或已不可用", 404);
        }
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF).cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "inline; filename=\"knowledge.pdf\"")
                .header("X-Content-Type-Options", "nosniff")
                .body(knowledge.source(id, sourceVersion, page));
    }

    @DeleteMapping("/{ids}")
    @PreAuthorize("@ss.hasPermi('nursing:knowledgeBase:remove')")
    @Log(title = "知识库", businessType = BusinessType.DELETE)
    public ResponseEntity<AjaxResult> delete(@PathVariable Long[] ids) {
        knowledge.delete(ids);
        return ResponseEntity.accepted().body(success());
    }

    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<AjaxResult> error(ServiceException ex) {
        int status = ex.getCode() == null ? 400 : ex.getCode();
        return ResponseEntity.status(status).body(AjaxResult.error(status, ex.getMessage()));
    }
}
