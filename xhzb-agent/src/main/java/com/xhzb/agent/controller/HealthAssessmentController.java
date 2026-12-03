package com.xhzb.agent.controller;



import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.xhzb.agent.domain.dto.AssessmentSubmission;
import com.xhzb.agent.service.impl.HealthAssessmentRunService;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.framework.config.SecurityConfig;
import com.xhzb.nursing.domain.dto.ElderAssessmentDto;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import com.xhzb.common.annotation.Log;
import com.xhzb.common.core.controller.BaseController;
import com.xhzb.common.core.domain.AjaxResult;
import com.xhzb.common.enums.BusinessType;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import com.xhzb.nursing.domain.HealthAssessment;
import com.xhzb.agent.service.IHealthAssessmentService;
import com.xhzb.common.utils.poi.ExcelUtil;
import com.xhzb.common.core.page.TableDataInfo;

/**
 * 健康评估记录Controller
 * 
 * @author hongbozcode
 * @date 2026-11-01
 */
@RestController
@RequestMapping("/nursing/healthAssessment")
@Tag(name = "健康评估记录相关接口")
public class HealthAssessmentController extends BaseController
{
    @Autowired
    private IHealthAssessmentService healthAssessmentService;
    @Autowired
    private HealthAssessmentRunService assessmentRuns;

    /**
     * 查询健康评估记录列表
     */
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:list,enterQuit:healthAssessment:details,enterQuit:healthAssessment:detailsSteps')")
    @GetMapping("/list")
    @Operation(summary = "查询健康评估记录列表")
    public TableDataInfo list(HealthAssessment healthAssessment)
    {
        startPage();
        List<HealthAssessment> list = healthAssessmentService.selectHealthAssessmentList(healthAssessment);
        return getDataTable(list);
    }

    /**
     * 导出健康评估记录列表
     */
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:export')")
    @Log(title = "健康评估记录", businessType = BusinessType.EXPORT)
    @PostMapping("/export")
    @Operation(summary = "导出健康评估记录列表")
    public void export(HttpServletResponse response, HealthAssessment healthAssessment)
    {
        List<HealthAssessment> list = healthAssessmentService.selectHealthAssessmentList(healthAssessment);
        ExcelUtil<HealthAssessment> util = new ExcelUtil<HealthAssessment>(HealthAssessment.class);
        util.exportExcel(response, list, "健康评估记录数据");
    }

    /**
     * 获取健康评估采集数据详细信息
     */
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:query,enterQuit:healthAssessment:details,enterQuit:healthAssessment:detailsSteps')")
    @GetMapping(value = "/{id}")
    @Operation(summary = "获取健康评估记录详细信息")
    public AjaxResult getInfo(@Schema(name = "健康评估记录ID", requiredMode = Schema.RequiredMode.REQUIRED)
            @PathVariable("id") Long id)
    {
        return success(healthAssessmentService.selectHealthAssessmentDataCollectionById(id));
    }

    /**
     * 新增健康评估记录
     */
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:add,enterQuit:healthAssessment:detailsSteps')")
    @PostMapping
    @Operation(summary = "新增健康评估记录")
    public AjaxResult add(@RequestBody ElderAssessmentDto dto)
    {
        if (dto.getId() != null) {
            throw new ServiceException("新增评估无需提供评估 ID", 400);
        }
        return success(healthAssessmentService.insertOrUpdateHealthAssessment(dto));
    }

    /**
     * 修改健康评估记录
     */
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:edit,enterQuit:healthAssessment:detailsSteps')")
    @PutMapping
    @Operation(summary = "修改健康评估记录")
    public AjaxResult edit(@RequestBody ElderAssessmentDto dto)
    {
        if (dto.getId() == null) {
            throw new ServiceException("修改评估需要评估 ID", 400);
        }
        return success(healthAssessmentService.insertOrUpdateHealthAssessment(dto));
    }

    /**
     * AI评估
     */
    @PostMapping("/assessmentData")
    @PreAuthorize("@ss.hasPermi('enterQuit:healthAssessment:detailsSteps') or "
            + "(#dto.id == null ? @ss.hasPermi('nursing:healthAssessment:add') : @ss.hasPermi('nursing:healthAssessment:edit'))")
    public CompletableFuture<AjaxResult> assessmentData(@RequestBody AssessmentSubmission dto,
                                                         HttpServletRequest request) {
        CompletableFuture<Long> result = assessmentRuns.submit(dto);
        // 仅允许已完成首次鉴权和评估受理的同一路径派发异步结果。
        request.setAttribute(SecurityConfig.AUTHORIZED_ASYNC_DISPATCH,
                request.getMethod() + " " + request.getServletPath());
        return result.thenApply(this::success);
    }

    /** 浏览器超时或断开后，按当前操作者的请求键恢复运行。 */
    @GetMapping("/runs/{requestId}")
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:add,nursing:healthAssessment:edit,enterQuit:healthAssessment:detailsSteps')")
    public AjaxResult run(@PathVariable String requestId) {
        return success(assessmentRuns.status(requestId));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:edit,enterQuit:healthAssessment:detailsSteps')")
    public AjaxResult cancel(@PathVariable Long id) {
        healthAssessmentService.cancel(id);
        return success();
    }

    /**
     * 查看评估详情(评估结果)
     * @return
     */
    @GetMapping("/report/{id}")
    @PreAuthorize("@ss.hasAnyPermi('nursing:healthAssessment:query,enterQuit:healthAssessment:details,enterQuit:healthAssessment:detailsSteps')")
    public AjaxResult getAssessmentDetail(@PathVariable Long id) {
        return success(healthAssessmentService.getAssessmentDetail(id));
    }

    /**
     * 删除健康评估记录
     */
    @PreAuthorize("@ss.hasPermi('nursing:healthAssessment:remove')")
    @Log(title = "健康评估记录", businessType = BusinessType.DELETE)
	@DeleteMapping("/{ids}")
    @Operation(summary = "删除健康评估记录")
    public AjaxResult remove(@Schema(name = "健康评估记录ID", requiredMode = Schema.RequiredMode.REQUIRED) @PathVariable Long[] ids)
    {
        return toAjax(healthAssessmentService.deleteHealthAssessmentByIds(ids));
    }
    /** 查看老人信息，填充入住申请。 */
    @PreAuthorize("@ss.hasPermi('nursing:checkIn:add')")
    @GetMapping("/elder/{id}")
    @Operation(summary = "查看老人入住基本信息")
    public AjaxResult elder(@PathVariable Long id) {
        return success(healthAssessmentService.getElderForCheckIn(id));
    }

}
