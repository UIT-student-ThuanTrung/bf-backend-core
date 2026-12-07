package com.bf.gateway;

import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import org.mockito.ArgumentMatchers;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import reactor.core.publisher.Flux;

@TestConfiguration(proxyBeanMethods = false)
class UnavailableRedisTestConfiguration {
    @Bean
    @Primary
    ReactiveStringRedisTemplate unavailableRedisTemplate() {
        var redis = mock(ReactiveStringRedisTemplate.class);
        when(redis.execute(ArgumentMatchers.<RedisScript<List<Long>>>any(), anyList(), anyList()))
                .thenReturn(Flux.error(new RedisConnectionFailureException("Redis unavailable in this test")));
        return redis;
    }
}
