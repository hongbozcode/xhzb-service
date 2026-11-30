package com.xhzb.nursing.domain.vo;

import java.time.LocalDate;

/**
 * 单条入住记录在指定业务日的生成或查询结果。
 *
 * @param checkInId 入住记录 ID，一位老人重新入住后使用新的入住记录标识
 * @param businessDate 按业务时区计算的任务日期
 * @param status 本次调用的结果状态
 * @param generatedCount 当天完成记录中的任务条数，暂无可返回的条数时为 null，无每日计划时为 0
 */
public record DailyNursingGenerationResult(long checkInId, LocalDate businessDate, Status status,
                                           Integer generatedCount) {
    /** 定时生成、手动补发和完成状态查询使用的结果状态。 */
    public enum Status {
        /** 本次生成了任务并写入当天的完成记录。 */
        GENERATED,
        /** 生成入口查到当天已有完成记录，直接返回当时的任务条数。 */
        ALREADY_DONE,
        /** 同一入住记录和业务日期已被其他执行线程持锁，本次立即返回。 */
        BUSY,
        /** 入住记录不存在，或者入住状态、日期或护理配置不满足生成条件。 */
        NOT_ELIGIBLE,
        /** 入住与配置符合条件，但当天的计划中没有可生成的每日项目。 */
        NO_DAILY_PLAN,
        /** 查询时还未读到完成记录，生成可能尚未开始、仍在执行或已经回滚。 */
        NOT_COMPLETED,
        /** 查询时已读取到当天的完成记录。 */
        COMPLETED
    }
}
