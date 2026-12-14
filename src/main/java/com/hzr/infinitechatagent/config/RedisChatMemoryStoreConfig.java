package com.hzr.infinitechatagent.config;

import dev.langchain4j.community.store.memory.chat.redis.RedisChatMemoryStore;
import dev.langchain4j.community.store.memory.chat.redis.StoreType;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@ConfigurationProperties(prefix = "spring.data.redis")
@Data
public class RedisChatMemoryStoreConfig {

    private String host;

    private int port;

    private String password;

    private long ttl;

    @Bean
    public RedisChatMemoryStore redisChatMemoryStore() {
        return RedisChatMemoryStore.builder()
                .host(host)
                .port(port)
                .password(password)
                .ttl(ttl)
                .user("default")
                // 默认的 JSON 模式会发送 JSON.GET/JSON.SET，需要 RedisJSON 模块
                // （redis/redis-stack）。换成普通 redis:7 镜像后用 STRING 模式，
                // 走普通的 GET/SETEX/DEL，不再依赖任何 Redis 模块。
                .storeType(StoreType.STRING)
                .build();
    }
}