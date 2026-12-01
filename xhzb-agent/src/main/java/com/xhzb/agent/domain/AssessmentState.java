package com.xhzb.agent.domain;

import com.baomidou.mybatisplus.annotation.TableName;
import com.xhzb.nursing.domain.HealthAssessment;
import lombok.Getter;
import lombok.Setter;

/** 评估执行使用的数据库状态及版本信息。 */
@Getter
@Setter
@TableName("health_assessment")
public class AssessmentState extends HealthAssessment {
    /** 当前输入版本。 */
    private Long inputRevision;
    /** 活动运行 ID。 */
    private String activeRunId;
    /** 当前私有体检报告 ID。 */
    private String privateReportFileId;
}
