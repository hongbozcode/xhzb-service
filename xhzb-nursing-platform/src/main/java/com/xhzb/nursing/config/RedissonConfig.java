package com.xhzb.nursing.config;

import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.config.Config;
import org.redisson.config.SingleServerConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.util.StringUtils;

/** 为护理任务生成服务提供单机 Redis 模式的 Redisson 客户端。 */
@Configuration
public class RedissonConfig {

    /**
     * 复用项目的 Redis 连接配置。参与同一批护理任务生成的应用实例需要连接同一个
     * Redis 服务和逻辑库，才能竞争同一个锁键。Spring 容器关闭时调用 shutdown 释放客户端资源。
     *
     * @param host Redis 主机地址
     * @param port Redis 端口，未配置时使用 6379
     * @param database Redis 逻辑库编号，未配置时使用 0
     * @param password Redis 密码，空值或纯空白时跳过密码配置
     * @return 由 Spring 管理的 Redisson 客户端
     */
    @Bean(destroyMethod = "shutdown")
    public RedissonClient redissonClient(
            @Value("${spring.data.redis.host}") String host,
            @Value("${spring.data.redis.port:6379}") int port,
            @Value("${spring.data.redis.database:0}") int database,
            @Value("${spring.data.redis.password:}") String password) {
        Config config = new Config();
        SingleServerConfig server = config.useSingleServer()
                .setAddress("redis://" + host + ":" + port)
                .setDatabase(database);

        if (StringUtils.hasText(password)) {
            server.setPassword(password);
        }

        return Redisson.create(config);
    }
}
