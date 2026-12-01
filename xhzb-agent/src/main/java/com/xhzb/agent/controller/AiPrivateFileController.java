package com.xhzb.agent.controller;

import com.xhzb.common.core.domain.AjaxResult;
import com.xhzb.agent.service.impl.AiPrivateFileService;
import com.xhzb.agent.service.impl.AiPrivateFileService.Purpose;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

/** 经过权限检查的私有 PDF 上传和预览入口。 */
@RestController
@RequestMapping("/nursing/aiFiles")
@RequiredArgsConstructor
public class AiPrivateFileController {
    private final AiPrivateFileService files;

    @PostMapping("/health")
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:add,nursing:healthAssessment:edit,enterQuit:healthAssessment:detailsSteps')")
    public AjaxResult uploadHealth(@RequestParam("file") MultipartFile file) {
        return AjaxResult.success(Map.of("fileId", files.upload(Purpose.HEALTH_REPORT, file)));
    }

    @GetMapping("/health/{id}")
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:query,enterQuit:healthAssessment:details,enterQuit:healthAssessment:detailsSteps')")
    public ResponseEntity<byte[]> health(@PathVariable String id) {
        return pdf(files.preview(Purpose.HEALTH_REPORT, id));
    }

    @PostMapping("/knowledge")
    @PreAuthorize("@ss.hasAnyPermi('nursing:knowledgeBase:add,nursing:knowledgeBase:edit')")
    public AjaxResult uploadKnowledge(@RequestParam("file") MultipartFile file) {
        return AjaxResult.success(Map.of("fileId", files.upload(Purpose.KNOWLEDGE_SOURCE, file)));
    }

    @GetMapping("/knowledge/{id}")
    @PreAuthorize("@ss.hasAnyPermi('nursing:knowledgeBase:query,nursing:knowledgeBase:add,nursing:knowledgeBase:edit')")
    public ResponseEntity<byte[]> knowledge(@PathVariable String id) {
        return pdf(files.preview(Purpose.KNOWLEDGE_SOURCE, id));
    }

    private ResponseEntity<byte[]> pdf(byte[] bytes) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_PDF)
                .cacheControl(CacheControl.noStore())
                .header("Content-Disposition", "inline; filename=\"report.pdf\"")
                .header("X-Content-Type-Options", "nosniff")
                .body(bytes);
    }
}
