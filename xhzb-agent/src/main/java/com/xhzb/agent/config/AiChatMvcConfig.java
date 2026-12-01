package com.xhzb.agent.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/** Servlet 流写入线程与响应兜底超时。 */
@Configuration
public class AiChatMvcConfig implements WebMvcConfigurer {
    public static final long MAX_RUN_SECONDS = 180;

    @Bean
    public ThreadPoolTaskExecutor aiChatServletExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("mvc-stream-");
        executor.setCorePoolSize(8);
        executor.setMaxPoolSize(32);
        executor.setQueueCapacity(64);
        return executor;
    }

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        // MVC 在这里做阻塞写入，WebClient 读取与定时器仍在自己的线程上。
        configurer.setTaskExecutor(aiChatServletExecutor());
        configurer.setDefaultTimeout((MAX_RUN_SECONDS + 15) * 1000);
    }
}
