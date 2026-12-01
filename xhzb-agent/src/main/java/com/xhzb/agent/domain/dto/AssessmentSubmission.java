package com.xhzb.agent.domain.dto;

import com.xhzb.nursing.domain.dto.ElderAssessmentDto;
import lombok.Data;
import lombok.EqualsAndHashCode;

/** 提交一次健康评估所需的表单和请求键。 */
@Data
@EqualsAndHashCode(callSuper = true)
public class AssessmentSubmission extends ElderAssessmentDto {
    /** 操作者生成的幂等请求键。 */
    private String requestId;
}
