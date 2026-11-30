package com.xhzb.nursing.job;

import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.CompletableFuture;

import com.xhzb.nursing.domain.vo.DailyNursingGenerationResult;
import com.xhzb.nursing.domain.vo.DailyNursingGenerationResult.Status;
import com.xhzb.nursing.mapper.NursingTaskGenerationMapper;
import com.xhzb.nursing.service.impl.DailyNursingGenerationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Component;

/**
 * 定时生成当日护理任务。调度线程分页读取候选入住记录，同一页内的记录交给业务线程池并行处理。
 * 每个启用开关的应用实例都会触发扫描，同一入住记录的跨实例互斥由生成服务负责。
 */
@Component
@ConditionalOnProperty(prefix = "nursing.task-generation", name = "enabled", havingValue = "true")
public class DailyNursingGenerationJob {
    private static final Logger log = LoggerFactory.getLogger(DailyNursingGenerationJob.class);
    /** 单页读取和派发的上限，控制本轮扫描同时提交给线程池的记录数。 */
    private static final int PAGE_SIZE = 8;
    private final NursingTaskGenerationMapper mapper;
    private final DailyNursingGenerationService service;
    private final ThreadPoolTaskExecutor executor;

    public DailyNursingGenerationJob(NursingTaskGenerationMapper mapper, DailyNursingGenerationService service,
            @Qualifier("threadPoolTaskExecutor") ThreadPoolTaskExecutor executor) {
        this.mapper = mapper;
        this.service = service;
        this.executor = executor;
    }

    /**
     * 默认在北京时间每天 00:05 触发，执行时间可通过配置覆盖。
     * 业务日期只在扫描开始时计算一次，整轮查询、加锁和写入都使用同一天。
     */
    @Scheduled(cron = "${nursing.task-generation.cron:0 5 0 * * *}",
            zone = DailyNursingGenerationService.BUSINESS_ZONE,
            scheduler = "scheduledExecutorService")
    public void generateToday() {
        LocalDate day = service.today();
        // 冻结本轮的 ID 上界，让扫描范围不会随新增入住记录持续扩大。
        long upperBound = mapper.findScanUpperBound();
        long afterId = 0;
        while (afterId < upperBound) {
            List<Long> ids = mapper.findCandidateIds(day, afterId, upperBound, PAGE_SIZE);
            if (ids.isEmpty()) {
                return;
            }
            // 同一条记录的加锁和事务都在执行该任务的线程里完成。
            CompletableFuture<?>[] page = ids.stream()
                    .map(id -> CompletableFuture.runAsync(() -> generateAndLog(id, day), executor))
                    .toArray(CompletableFuture[]::new);
            // 等当前页的处理结束再取下一页，避免扫描速度过快时累计大量待执行任务。
            CompletableFuture.allOf(page).join();
            // SQL 按 ID 升序返回，使用本页最后一个 ID 作为下一页的排他游标。
            afterId = ids.get(ids.size() - 1);
        }
    }

    /**
     * 处理一条入住记录并记录结果。生成异常交给日志定位，其余入住记录可以继续处理。
     *
     * @param checkInId 入住记录 ID
     * @param day 本轮扫描固定使用的业务日期
     */
    private void generateAndLog(long checkInId, LocalDate day) {
        try {
            DailyNursingGenerationResult result = service.generateOne(checkInId, day);
            if (result.status() == Status.GENERATED || result.status() == Status.BUSY) {
                log.info("护理生成 checkInId={}, day={}, status={}, count={}, worker={}",
                        checkInId, day, result.status(), result.generatedCount(), Thread.currentThread().getName());
            }
        } catch (RuntimeException e) {
            log.error("护理生成失败，可按入住记录补发，checkInId={}, day={}", checkInId, day, e);
        }
    }
}
