package com.xhzb.nursing.domain.dto;

import lombok.Data;

/**
 * 每日护理计划项的查询结果。Mapper 将入住信息和护理项目配置合并到这个对象，
 * 事务服务再根据执行频次将一条计划项展开为若干条护理任务。
 */
@Data
public class DailyNursingPlanItem {
    /** 护理计划与护理项目的关联记录 ID，用于定位执行时间或频次配置错误。 */
    private Long planItemId;
    /** 老人 ID，写入任务以便按老人查询。生成的互斥范围由入住记录 ID 确定。 */
    private Long elderId;
    /** 从入住记录读取的老人姓名，随生成的任务一起保存。 */
    private String elderName;
    /** 从入住记录读取的床位编号，随生成的任务一起保存。 */
    private String bedNumber;
    /** 对应护理项目的 ID，写入任务的项目字段。 */
    private Integer projectId;
    /** 查询时的护理项目名称，随生成的任务一起保存。 */
    private String projectName;
    /** 计划项配置的服务时点，支持 HH:mm 和 HH:mm:ss，拼接业务日期得到预计服务时间。 */
    private String executeTime;
    /** 一天生成的任务条数，须为正数。同一计划项展开的任务共用配置中的服务时点。 */
    private Integer executeFrequency;
}
