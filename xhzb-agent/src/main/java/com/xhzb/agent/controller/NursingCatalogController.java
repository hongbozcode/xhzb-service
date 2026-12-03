package com.xhzb.agent.controller;

import com.xhzb.agent.domain.dto.AiChatRequest;
import com.xhzb.agent.service.impl.NursingCatalogService;
import com.xhzb.agent.service.impl.NursingCatalogService.Catalog;
import com.xhzb.common.core.controller.BaseController;
import com.xhzb.common.core.domain.AjaxResult;
import com.xhzb.common.core.page.TableDataInfo;
import com.xhzb.common.exception.ServiceException;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/** 客服运行的护理项目、等级和计划列表与详情。 */
@RestController
@RequestMapping("/ai/chat/catalog")
@RequiredArgsConstructor
public class NursingCatalogController extends BaseController {
    private final NursingCatalogService catalog;

    /** 查询分页后的启用目录。 */
    @GetMapping("/{resource}/list")
    public TableDataInfo<Map<String, Object>> list(@PathVariable Catalog resource,
                              @RequestHeader("X-Run-Id") @Pattern(regexp = AiChatRequest.WIRE_ID) String runId,
                              @RequestHeader("X-Trace-Id") @Pattern(regexp = AiChatRequest.WIRE_ID) String traceId,
                              @RequestParam(required = false) @Size(max = 64) String name,
                              @RequestParam(required = false) @Size(max = 64) String planName,
                              @RequestParam(defaultValue = "1") @Min(1) @Max(100) int pageNum,
                              @RequestParam(defaultValue = "8") @Min(1) @Max(10) int pageSize) {
        if ((resource == Catalog.plans && name != null) || (resource != Catalog.plans && planName != null)) {
            throw new ServiceException("目录名称参数不匹配", 400);
        }
        return catalog.list(getUserId(), runId, traceId, resource, name == null ? planName : name, pageNum, pageSize);
    }

    /** 使用当前活动运行与当前用户令牌重新查询指定条目。 */
    @GetMapping("/{resource}/{id}")
    public AjaxResult detail(@PathVariable Catalog resource, @PathVariable @Positive long id,
                             @RequestHeader("X-Run-Id") @Pattern(regexp = AiChatRequest.WIRE_ID) String runId,
                             @RequestHeader("X-Trace-Id") @Pattern(regexp = AiChatRequest.WIRE_ID) String traceId) {
        return success(catalog.detail(getUserId(), runId, traceId, resource, id));
    }

    /** 将受控的权限、范围和校验失败映射为 HTTP 状态。 */
    @ExceptionHandler(ServiceException.class)
    public ResponseEntity<AjaxResult> controlledError(ServiceException error) {
        int status = error.getCode() == null ? 400 : error.getCode();
        return ResponseEntity.status(status).body(AjaxResult.error(status, error.getMessage()));
    }
}
