package com.xhzb.agent.service.impl;

import cn.hutool.json.JSONUtil;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.xhzb.common.exception.ServiceException;
import com.xhzb.common.utils.DateUtils;
import com.xhzb.common.utils.SecurityUtils;
import com.xhzb.agent.domain.AiAssessmentRun;
import com.xhzb.agent.domain.AssessmentState;
import com.xhzb.agent.mapper.AssessmentStateMapper;
import com.xhzb.nursing.domain.HealthAssessment;
import com.xhzb.nursing.domain.HealthAssessmentDataCollection;
import com.xhzb.nursing.domain.HealthAssessmentReport;
import com.xhzb.nursing.domain.dto.BasicInfo;
import com.xhzb.nursing.domain.dto.ElderAssessmentDto;
import com.xhzb.nursing.domain.vo.AssessmentElderVo;
import com.xhzb.agent.mapper.AiAssessmentRunMapper;
import com.xhzb.nursing.mapper.HealthAssessmentMapper;
import com.xhzb.nursing.service.IHealthAssessmentReportService;
import com.xhzb.nursing.service.IHealthAssessmentDataCollectionService;
import com.xhzb.agent.service.IHealthAssessmentService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.BeanUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** 评估草稿、访问范围和运行状态的共享事务操作。 */
@Service
@RequiredArgsConstructor
public class HealthAssessmentServiceImpl extends ServiceImpl<HealthAssessmentMapper, HealthAssessment>
        implements IHealthAssessmentService {
    private final IHealthAssessmentDataCollectionService collections;
    private final IHealthAssessmentReportService reports;
    private final AiPrivateFileService files;
    private final AiAssessmentRunMapper runs;
    private final AssessmentStateMapper states;

    @Override
    public HealthAssessmentDataCollection selectHealthAssessmentDataCollectionById(Long id) {
        requireOwned(getById(id), SecurityUtils.getUserId());
        return collections.getById(id);
    }

    @Override
    public List<HealthAssessment> selectHealthAssessmentList(HealthAssessment filter) {
        Long actor = SecurityUtils.getUserId();
        return list(Wrappers.<HealthAssessment>lambdaQuery()
                .eq(!SecurityUtils.isAdmin(actor), HealthAssessment::getCreateBy, actor.toString())
                .like(StringUtils.hasText(filter.getElderName()), HealthAssessment::getElderName, filter.getElderName())
                .eq(StringUtils.hasText(filter.getIdCard()), HealthAssessment::getIdCard, filter.getIdCard())
                .eq(filter.getElderId() != null, HealthAssessment::getElderId, filter.getElderId())
                .eq(filter.getCoreSuggestion() != null, HealthAssessment::getCoreSuggestion, filter.getCoreSuggestion())
                .eq(filter.getCheckInStatus() != null, HealthAssessment::getCheckInStatus, filter.getCheckInStatus())
                .eq(filter.getEvaluationProgress() != null, HealthAssessment::getEvaluationProgress,
                        filter.getEvaluationProgress()));
    }

    /** 草稿保存采用同一把记录行锁，不能覆盖正在使用的输入。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public Long insertOrUpdateHealthAssessment(ElderAssessmentDto dto) {
        Long actor = SecurityUtils.getUserId();
        AssessmentState current = dto.getId() == null ? null : lockOwned(dto.getId(), actor);
        if (current != null) {
            requireEditing(current);
        }
        return saveForm(dto, actor, current).getId();
    }

    AssessmentState lockOwned(Long id, Long actor) {
        AssessmentState assessment = states.selectForUpdate(id);
        requireOwned(assessment, actor);
        return assessment;
    }

    static void requireOwned(HealthAssessment assessment, Long actor) {
        if (assessment == null || (!SecurityUtils.isAdmin(actor)
                && !actor.toString().equals(assessment.getCreateBy()))) {
            throw new ServiceException("评估记录不存在或无权访问", 404);
        }
    }

    void requireEditing(AssessmentState current) {
        if (!Integer.valueOf(0).equals(current.getEvaluationProgress())) {
            throw new ServiceException("评估已完成或已取消", 409);
        }
        if (current.getActiveRunId() != null) {
            AiAssessmentRun active = runs.selectById(current.getActiveRunId());
            if (active != null && "running".equals(active.getStatus())) {
                if (active.getDeadlineAt() > System.currentTimeMillis()) {
                    throw new ServiceException("评估正在进行，请查询原运行", 409);
                }
                terminateActive(current, "failed", "TIMEOUT");
            } else {
                clearActive(current.getId());
                current.setActiveRunId(null);
            }
        }
    }

    /** 草稿允许分步保存，缺省步骤保留原有数据。 */
    AssessmentState saveForm(ElderAssessmentDto dto, Long actor, AssessmentState current) {
        BasicInfo basic = dto.getBasicInfo();
        AssessmentState row = new AssessmentState();
        row.setInputRevision(current == null ? 1L : current.getInputRevision() + 1);
        if (basic != null) {
            if (!StringUtils.hasText(basic.getElderName()) || basic.getElderName().length() > 50
                    || !StringUtils.hasText(basic.getIdCard()) || basic.getIdCard().length() > 18) {
                throw new ServiceException("请填写有效的老人姓名和身份证号码", 400);
            }
            row.setElderName(basic.getElderName());
            row.setIdCard(basic.getIdCard());
        }
        if (current == null) {
            if (basic == null) {
                throw new ServiceException("请填写老人基本信息", 400);
            }
            row.setCreateBy(actor.toString());
            row.setCreateTime(DateUtils.getNowDate());
            row.setCheckInStatus(0);
            row.setEvaluationProgress(0);
            if (baseMapper.insertHealthAssessment(row) != 1) {
                throw new ServiceException("评估记录保存失败");
            }
        } else {
            row.setId(current.getId());
        }
        if (dto.getHealthAssessmentDto() != null && dto.getHealthAssessmentDto().getRecent30Days() != null) {
            String fileId = dto.getHealthAssessmentDto().getRecent30Days().getMedicalReport();
            if (StringUtils.hasText(fileId)) {
                if (fileId.startsWith("https://") && current != null && current.getPrivateReportFileId() == null
                        && isUnchangedLegacyFile(row.getId(), fileId)) {
                    // 允许保存包含原引用的旧草稿。正式评估仍需要私有文件。
                } else {
                    files.bind(fileId, AiPrivateFileService.Purpose.HEALTH_REPORT, actor, row.getId());
                    row.setPrivateReportFileId(fileId);
                }
            } else if (current != null && current.getPrivateReportFileId() != null) {
                states.update(null, Wrappers.<AssessmentState>lambdaUpdate().eq(AssessmentState::getId, row.getId())
                        .set(AssessmentState::getPrivateReportFileId, null));
            }
        }
        if (states.updateById(row) != 1) {
            throw new ServiceException("评估版本保存失败");
        }

        HealthAssessmentDataCollection collection = new HealthAssessmentDataCollection();
        collection.setId(row.getId());
        collection.setBasicInfo(json(basic));
        collection.setHealthAssessment(json(dto.getHealthAssessmentDto()));
        collection.setDailyLivingActivities(json(dto.getDailyLivingActivities()));
        collection.setMentalState(json(dto.getMentalState()));
        collection.setPerceptionCommunication(json(dto.getPerceptionAndCommunication()));
        collection.setSocialParticipation(json(dto.getSocialParticipation()));
        if (!collections.saveOrUpdate(collection)) {
            throw new ServiceException("评估采集数据保存失败");
        }
        return row;
    }

    private boolean isUnchangedLegacyFile(Long id, String url) {
        HealthAssessmentDataCollection previous = collections.getById(id);
        if (previous == null || !StringUtils.hasText(previous.getHealthAssessment())) {
            return false;
        }
        var health = JSONUtil.parseObj(previous.getHealthAssessment()).getJSONObject("recent30Days");
        return health != null && url.equals(health.getStr("medicalReport"));
    }

    private String json(Object value) {
        return value == null ? null : JSONUtil.toJsonStr(value);
    }

    @Override
    public HealthAssessmentReport getAssessmentDetail(Long id) {
        requireOwned(getById(id), SecurityUtils.getUserId());
        return reports.lambdaQuery().eq(HealthAssessmentReport::getHealthAssessmentId, id.toString()).one();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int deleteHealthAssessmentByIds(Long[] ids) {
        Long actor = SecurityUtils.getUserId();
        List<AssessmentState> owned = Arrays.stream(ids).distinct().sorted()
                .map(id -> lockOwned(id, actor)).toList();
        for (AssessmentState row : owned) {
            terminateActive(row, "cancelled", "DELETED");
            // 报告可能已被入住业务引用，因此保留归档数据，读取仍要求主记录存在。
            removeById(row.getId());
        }
        return owned.size();
    }

    @Override
    @Transactional(rollbackFor = Exception.class)
    public int deleteHealthAssessmentById(Long id) {
        return deleteHealthAssessmentByIds(new Long[]{id});
    }

    /** 必须持有评估记录行锁。取消与完成在同一事务顺序中竞争。 */
    @Override
    @Transactional(rollbackFor = Exception.class)
    public void cancel(Long id) {
        AssessmentState row = lockOwned(id, SecurityUtils.getUserId());
        if (Integer.valueOf(0).equals(row.getEvaluationProgress())) {
            terminateActive(row, "cancelled", "CANCELLED");
            update(Wrappers.<HealthAssessment>lambdaUpdate().eq(HealthAssessment::getId, id)
                    .set(HealthAssessment::getEvaluationProgress, 2));
        }
    }

    void terminateActive(AssessmentState row, String status, String reason) {
        if (row.getActiveRunId() == null) {
            return;
        }
        runs.update(null, Wrappers.<AiAssessmentRun>lambdaUpdate()
                .eq(AiAssessmentRun::getRunId, row.getActiveRunId())
                .eq(AiAssessmentRun::getStatus, "running")
                .set(AiAssessmentRun::getStatus, status)
                .set(AiAssessmentRun::getErrorCode, reason)
                .set(AiAssessmentRun::getFinishedAt, System.currentTimeMillis()));
        clearActive(row.getId());
        row.setActiveRunId(null);
    }

    private void clearActive(Long id) {
        states.update(null, Wrappers.<AssessmentState>lambdaUpdate().eq(AssessmentState::getId, id)
                .set(AssessmentState::getActiveRunId, null));
    }

    /** 采集表以评估 ID 为主键，显式转换到入住表单。 */
    @Override
    public AssessmentElderVo getElderForCheckIn(Long id) {
        HealthAssessment assessment = getById(id);
        requireOwned(assessment, SecurityUtils.getUserId());
        HealthAssessmentDataCollection collection = collections.getById(id);
        if (collection == null || !StringUtils.hasText(collection.getBasicInfo())) {
            throw new ServiceException("评估基本信息不存在");
        }
        BasicInfo basic = JSONUtil.toBean(collection.getBasicInfo(), BasicInfo.class);
        AssessmentElderVo vo = new AssessmentElderVo();
        BeanUtils.copyProperties(basic, vo);
        vo.setName(basic.getElderName());
        vo.setIdCardNo(basic.getIdCard());
        vo.setPhone(basic.getElderContact());
        vo.setCoreSuggestion(assessment.getCoreSuggestion());
        return vo;
    }
}
