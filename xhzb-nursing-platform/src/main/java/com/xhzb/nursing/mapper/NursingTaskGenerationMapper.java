package com.xhzb.nursing.mapper;

import java.time.LocalDate;
import java.util.List;

import com.xhzb.nursing.domain.NursingTask;
import com.xhzb.nursing.domain.dto.DailyNursingPlanItem;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

/** 每日护理任务生成的数据访问接口，提供候选入住扫描、计划查询、行锁和批量写入。 */
@Mapper
public interface NursingTaskGenerationMapper {
    /**
     * 获取本轮扫描的入住 ID 上界。扫描开始后新增且超过该上界的记录留给后续触发处理。
     *
     * @return 当前最大的入住记录 ID，表为空时返回 0
     */
    long findScanUpperBound();

    /**
     * 按入住 ID 升序筛选业务日内仍在住的记录。具体的护理配置由生成事务再次检查。
     *
     * @param day 业务日期
     * @param afterId 上一页最后一个入住 ID，首次查询传入 0
     * @param upperBound 本轮扫描可访问的最大入住 ID，包含此值
     * @param limit 本页最多返回的记录数
     * @return 本页候选入住记录的 ID
     */
    List<Long> findCandidateIds(@Param("day") LocalDate day, @Param("afterId") long afterId,
            @Param("upperBound") long upperBound, @Param("limit") int limit);

    /**
     * 在当前事务中按主键锁定入住记录。对同一入住记录的生成事务会在读取完成记录前串行化。
     *
     * @param checkInId 入住记录 ID
     * @return 已加锁的记录 ID，找不到该入住记录时返回 null
     */
    Long lockCheckIn(@Param("checkInId") long checkInId);

    /**
     * 查询指定入住记录在业务日内的完成记录。此查询也用于生成前的重复执行检查。
     *
     * @param checkInId 入住记录 ID
     * @param day 业务日期
     * @return 完成记录中的任务条数，没有完成记录时返回 null
     */
    Integer findCompletedCount(@Param("checkInId") long checkInId, @Param("day") LocalDate day);

    /**
     * 检查老人和入住记录是否符合在住条件，以及当天生效的护理等级和计划是否均已启用。
     *
     * @param checkInId 入住记录 ID
     * @param day 业务日期，用于判断入住和护理配置的生效区间
     * @return 满足全部生成前置条件时返回 true
     */
    boolean isEligible(@Param("checkInId") long checkInId, @Param("day") LocalDate day);

    /**
     * 从当天生效的护理计划中读取按天执行且已启用的项目，供事务服务按频次展开。
     *
     * @param checkInId 入住记录 ID
     * @param day 业务日期
     * @return 每日计划项及生成任务所需的入住信息
     */
    List<DailyNursingPlanItem> findDailyItems(@Param("checkInId") long checkInId, @Param("day") LocalDate day);

    /**
     * 在当前生成事务中用一条 INSERT 写入一批护理任务，所有批次由调用方统一提交。
     *
     * @param tasks 本次 SQL 要插入的非空任务列表
     * @return 受影响的行数
     */
    int insertTasks(@Param("tasks") List<NursingTask> tasks);

    /**
     * 在任务批次全部写入后记录当天的生成结果，完成记录和任务使用同一个事务。
     *
     * @param checkInId 入住记录 ID
     * @param day 业务日期
     * @param count 当天生成的任务总条数
     * @return 受影响的行数
     */
    int insertCompleted(@Param("checkInId") long checkInId, @Param("day") LocalDate day, @Param("count") int count);
}
