package com.xhzb.nursing.service.impl;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

import com.xhzb.common.exception.ServiceException;
import com.xhzb.nursing.domain.NursingTask;
import com.xhzb.nursing.domain.dto.DailyNursingPlanItem;
import com.xhzb.nursing.domain.vo.DailyNursingGenerationResult;
import com.xhzb.nursing.domain.vo.DailyNursingGenerationResult.Status;
import com.xhzb.nursing.mapper.NursingTaskGenerationMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * 以单条入住记录为事务边界，根据当天生效的护理计划生成任务。
 * 任务与完成记录一起提交，使提交前失败的记录可以重新生成整组任务。
 */
@Service
public class DailyNursingGenerationTransaction {
    /** 单条 INSERT 包含的任务条数上限，用于控制 SQL 大小。 */
    private static final int INSERT_BATCH_SIZE = 100;
    /** 护理任务表中的待执行状态。 */
    private static final int WAITING_FOR_SERVICE = 1;
    private final NursingTaskGenerationMapper mapper;

    public DailyNursingGenerationTransaction(NursingTaskGenerationMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 对单条入住记录执行生成事务。先锁定入住记录，再判断当天是否已完成，
     * 最后展开计划、分批写入任务并记录完成结果。调用方通过 Spring 代理进入事务，
     * 事务结束后才释放外层 Redisson 锁。
     *
     * @param checkInId 入住记录 ID
     * @param day 业务日期，用于判定有效计划和计算预计服务时间
     * @return 生成结果、已有完成结果或无法生成的原因
     */
    @Transactional(isolation = Isolation.READ_COMMITTED, rollbackFor = Exception.class)
    public DailyNursingGenerationResult generate(long checkInId, LocalDate day) {
        // 同一入住记录的生成事务在此串行。等待前一事务提交后，再读取最新完成记录。
        if (mapper.lockCheckIn(checkInId) == null) {
            return new DailyNursingGenerationResult(checkInId, day, Status.NOT_ELIGIBLE, null);
        }
        Integer completedCount = mapper.findCompletedCount(checkInId, day);
        if (completedCount != null) {
            return new DailyNursingGenerationResult(checkInId, day, Status.ALREADY_DONE, completedCount);
        }
        // 分页查出的只是候选记录，写入前重新检查入住状态和计划是否仍然有效。
        if (!mapper.isEligible(checkInId, day)) {
            return new DailyNursingGenerationResult(checkInId, day, Status.NOT_ELIGIBLE, null);
        }
        List<DailyNursingPlanItem> planItems = mapper.findDailyItems(checkInId, day);
        if (planItems.isEmpty()) {
            // 没有可生成的每日项目时保留补发机会，后续配置完善后可重新触发。
            return new DailyNursingGenerationResult(checkInId, day, Status.NO_DAILY_PLAN, 0);
        }

        List<NursingTask> tasks = new ArrayList<>();
        for (DailyNursingPlanItem item : planItems) {
            int frequency = item.getExecuteFrequency();
            if (frequency < 1) {
                throw new ServiceException("护理计划项频次必须为正数，ID=" + item.getPlanItemId());
            }
            LocalDateTime estimatedTime;
            try {
                estimatedTime = day.atTime(LocalTime.parse(item.getExecuteTime().trim()));
            } catch (DateTimeParseException e) {
                throw new ServiceException("护理计划项执行时间格式有误，ID=" + item.getPlanItemId());
            }
            // 频次决定任务条数，同一计划项展开的任务共用一个预计服务时点。
            for (int occurrence = 0; occurrence < frequency; occurrence++) {
                NursingTask task = new NursingTask();
                task.setElderId(item.getElderId());
                task.setElderName(item.getElderName());
                task.setBedNumber(item.getBedNumber());
                task.setProjectId(item.getProjectId());
                task.setProjectName(item.getProjectName());
                task.setEstimatedServerTime(estimatedTime);
                task.setStatus(WAITING_FOR_SERVICE);
                tasks.add(task);
            }
        }
        // 分批执行 INSERT，所有批次都在同一个事务中，任一批次失败时整组回滚。
        for (int from = 0; from < tasks.size(); from += INSERT_BATCH_SIZE) {
            int to = Math.min(from + INSERT_BATCH_SIZE, tasks.size());
            mapper.insertTasks(tasks.subList(from, to));
        }
        // 完成记录与任务一同提交，用于后续触发时跳过已生成的整组任务。
        mapper.insertCompleted(checkInId, day, tasks.size());
        return new DailyNursingGenerationResult(checkInId, day, Status.GENERATED, tasks.size());
    }
}
