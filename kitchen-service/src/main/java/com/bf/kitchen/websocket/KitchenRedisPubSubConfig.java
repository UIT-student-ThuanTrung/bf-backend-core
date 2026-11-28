package com.bf.kitchen.websocket;

import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.ChannelTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

import java.nio.charset.StandardCharsets;

/**
 * NFR-11: Bridge nhận sự kiện từ Redis Pub/Sub channel và phân phối xuống WebSocket SimpleBroker cục bộ.
 * Tự động kích hoạt khi kitchen.redis.pubsub-enabled=true và có RedisConnectionFactory.
 */
@Configuration
@ConditionalOnProperty(name = "kitchen.redis.pubsub-enabled", havingValue = "true")
@ConditionalOnBean(RedisConnectionFactory.class)
@Slf4j
public class KitchenRedisPubSubConfig {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Value("${kitchen.redis.channel:bf:kitchen:events}")
    private String redisChannel;

    @Bean
    public RedisMessageListenerContainer kitchenRedisMessageListenerContainer(
            RedisConnectionFactory connectionFactory,
            KitchenEventPublisher eventPublisher) {

        RedisMessageListenerContainer container = new RedisMessageListenerContainer();
        container.setConnectionFactory(connectionFactory);

        MessageListener listener = (Message message, byte[] pattern) -> {
            try {
                String json = new String(message.getBody(), StandardCharsets.UTF_8);
                KitchenRealtimeEvent event = objectMapper.readValue(json, KitchenRealtimeEvent.class);
                eventPublisher.deliverLocally(event);
            } catch (Exception ex) {
                log.error("[KITCHEN REDIS SUBSCRIBER] Failed to process Redis event: {}", ex.getMessage());
            }
        };

        container.addMessageListener(listener, new ChannelTopic(redisChannel));
        log.info("[KITCHEN REDIS SUBSCRIBER] Listening on Redis Pub/Sub channel: {}", redisChannel);
        return container;
    }
}
