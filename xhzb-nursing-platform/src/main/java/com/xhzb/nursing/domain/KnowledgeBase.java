package com.xhzb.nursing.domain;

import com.xhzb.common.annotation.Excel;
import io.swagger.v3.oas.annotations.media.Schema;
import lombok.Data;
import com.xhzb.common.core.domain.BaseEntity;

/**
 * 知识库对象 knowledge_base
 * 
 * @author hongbozcode
 * @date 2026-11-03
 */
@Data
@Schema(description = "知识库对象")
public class KnowledgeBase extends BaseEntity
{
    private static final long serialVersionUID = 1L;

    /** $column.columnComment */
    @Schema(title = "$column.columnComment")
    private Long id;

    /** 知识标题 */
    @Schema(title = "知识标题")
    @Excel(name = "知识标题")
    private String title;

    /** 分类 */
    @Schema(title = "分类")
    @Excel(name = "分类")
    private String category;

    /** 标签数组 */
    @Schema(title = "标签数组")
    @Excel(name = "标签数组")
    private String tags;

    /** 状态 0-禁用  1-启用 */
    @Schema(title = "状态 0-禁用  1-启用")
    @Excel(name = "状态 0-禁用  1-启用")
    private Integer status;

    /** 优先级(1-5) */
    @Schema(title = "优先级(1-5)")
    @Excel(name = "优先级(1-5)")
    private String priority;

    /** 最新保存的源文件版本。 */
    private Long sourceVersion;
    /** 当前服务的原文版本。 */
    private Long activeSourceVersion;
    /** 当前可检索构建。 */
    private String activeBuildId;
    /** 最新解析任务。 */
    private String currentJobId;
    /** 解析状态摘要。 */
    private String parseStatus;
    /** 解析任务最近上报的阶段。 */
    private String parseStage;
    /** 解析任务最近失败的原因码。 */
    private String parseErrorCode;
    /** 逻辑删除时间。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private Long deletedAt;
    /** 本次写入是否替换了文件。 */
    @com.fasterxml.jackson.annotation.JsonIgnore
    private boolean newFile;
}
