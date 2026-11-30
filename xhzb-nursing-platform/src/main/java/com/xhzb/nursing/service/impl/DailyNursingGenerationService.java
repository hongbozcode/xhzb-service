package com.xhzb.nursing.service.impl;

import java.time.LocalDate;
import java.time.ZoneId;

import com.xhzb.nursing.domain.vo.DailyNursingGenerationResult;
import com.xhzb.nursing.domain.vo.DailyNursingGenerationResult.Status;
import com.xhzb.nursing.mapper.NursingTaskGenerationMapper;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * 定时生成与手动补发共用的业务入口。按入住记录和业务日期取得 Redisson 锁，
 * 再调用独立的事务服务写入任务。重复触发时由事务服务检查当天的完成记录。
 */
@Service
public class DailyNursingGenerationService {
    private static final Logger log = LoggerFactory.getLogger(DailyNursingGenerationService.class);
    /** 定时触发、锁键和完成记录共用的业务时区。 */
    public static final String BUSINESS_ZONE = "Asia/Shanghai";
    private final RedissonClient redissonClient;
    private final DailyNursingGenerationTransaction transactionService;
    private final NursingTaskGenerationMapper mapper;

    public DailyNursingGenerationService(RedissonClient redissonClient,
            DailyNursingGenerationTransaction transactionService, NursingTaskGenerationMapper mapper) {
        this.redissonClient = redissonClient;
        this.transactionService = transactionService;
        this.mapper = mapper;
    }

    /**
     * 以北京时间计算当前业务日期，供定时扫描和人工补发统一使用。
     *
     * @return 当前业务日期
     */
    public LocalDate today() {
        return LocalDate.now(ZoneId.of(BUSINESS_ZONE));
    }

    /**
     * 为单条入住记录生成指定业务日的任务。同一线程加锁、调用事务服务并解锁，
     * 不同入住记录使用不同锁键，可以并行处理。
     *
     * @param checkInId 入住记录 ID，区分同一老人的不同入住记录
     * @param day 扫描或补发入口确定的业务日期
     * @return 本次生成的结果，锁竞争失败时返回 BUSY
     */
    public DailyNursingGenerationResult generateOne(long checkInId, LocalDate day) {
        RLock lock = redissonClient.getLock("nursing:generate:" + checkInId + ":" + day);
        // 锁已被占用时立即返回。成功时使用 Redisson 的看门狗机制续期。
        if (!lock.tryLock()) {
            return new DailyNursingGenerationResult(checkInId, day, Status.BUSY, null);
        }
        try {
            // 通过独立的事务 Bean 执行，等待本次事务提交或回滚后再释放锁。
            return transactionService.generate(checkInId, day);
        } finally {
            try {
                lock.unlock();
            } catch (RuntimeException e) {
                // 解锁异常单独记录，保留事务方法原本的返回结果或业务异常。
                log.warn("护理生成释放锁失败，checkInId={}, day={}", checkInId, day, e);
            }
        }
    }

    /**
     * 查询已提交的生成结果，无需获取生成锁。未查到完成记录时，生成可能尚未触发、
     * 正在其他线程中执行或已经回滚。
     *
     * @param checkInId 入住记录 ID
     * @param day 业务日期
     * @return 完成状态及已记录的生成条数
     */
    public DailyNursingGenerationResult inspect(long checkInId, LocalDate day) {
        Integer count = mapper.findCompletedCount(checkInId, day);
        return new DailyNursingGenerationResult(checkInId, day,
                count == null ? Status.NOT_COMPLETED : Status.COMPLETED, count);
    }
}
