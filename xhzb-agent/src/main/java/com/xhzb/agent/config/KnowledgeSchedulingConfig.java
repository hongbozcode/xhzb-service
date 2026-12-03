package com.xhzb.agent.config;

import com.xhzb.agent.service.IKnowledgeService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskScheduler;

import java.time.Duration;
import java.time.Instant;

/** 启动后周期处理超过保留期的私有知识原文。 */
@Configuration(proxyBeanMethods = false)
public class KnowledgeSchedulingConfig {
    @Bean
    ThreadPoolTaskScheduler knowledgeFileScheduler() {
        ThreadPoolTaskScheduler scheduler = new ThreadPoolTaskScheduler();
        scheduler.setThreadNamePrefix("knowledge-file-cleanup-");
        scheduler.setPoolSize(1);
        return scheduler;
    }

    /** 使用专用定时资源，避免随知识任务启动其他模块中的定时方法。 */
    @Bean
    ApplicationRunner scheduleKnowledgeFiles(ThreadPoolTaskScheduler knowledgeFileScheduler, IKnowledgeService knowledge,
            @Value("${xhzb.ai.knowledge.file-cleanup-delay-ms:60000}") long intervalMillis) {
        Duration interval = Duration.ofMillis(Math.max(intervalMillis, 1000));
        return args -> knowledgeFileScheduler.scheduleWithFixedDelay(
                knowledge::purgeRetiredFiles, Instant.now().plus(interval), interval);
    }
}
