package com.bf.kitchen.websocket;

import com.bf.kitchen.push.WaiterPush;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.UUID;

@Component
@Slf4j
public class KitchenEventPublisher {

    public static final String EVENT_DISH_AVAILABILITY_CHANGED = "DISH_AVAILABILITY_CHANGED";
    public static final String EVENT_PRINT_JOB_CREATED = "PRINT_JOB_CREATED";
    public static final String EVENT_PRINT_JOB_RETRIED = "PRINT_JOB_RETRIED";
    public static final String EVENT_PRINT_JOB_REROUTED = "PRINT_JOB_REROUTED";
    public static final String EVENT_PRINT_JOB_FAILED = "PRINT_JOB_FAILED";
    public static final String EVENT_PRINTER_STATUS_CHANGED = "PRINTER_STATUS_CHANGED";

    private final SimpMessagingTemplate messagingTemplate;
    private final StringRedisTemplate stringRedisTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Value("${kitchen.redis.pubsub-enabled:false}")
    private boolean redisPubSubEnabled = false;

    @Value("${kitchen.redis.channel:bf:kitchen:events}")
    private String redisChannel = "bf:kitchen:events";

    public KitchenEventPublisher(SimpMessagingTemplate messagingTemplate) {
        this(messagingTemplate, null);
    }

    @Autowired
    public KitchenEventPublisher(
            SimpMessagingTemplate messagingTemplate,
            @Autowired(required = false) StringRedisTemplate stringRedisTemplate) {
        this.messagingTemplate = messagingTemplate;
        this.stringRedisTemplate = stringRedisTemplate;
    }

    public static void afterCommit(Runnable publication) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            publication.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                publication.run();
            }
        });
    }

    private WaiterPush waiterPush;

    @Autowired(required = false)
    void configureWaiterPush(WaiterPush push) {
        waiterPush = push;
    }

    public void publishEvent(KitchenRealtimeEvent event) {
        if (event == null || event.getTenantId() == null || event.getBranchId() == null) {
            log.warn("[KITCHEN WS PUBLISH] Missing tenantId or branchId in event");
            return;
        }

        // Luôn phân phối trực tiếp tới SimpleBroker cục bộ cho các kết nối hiện tại
        if (waiterPush != null && waiterPush.enabled() && "ITEM_STATUS_CHANGED".equals(event.getEventType())
                && "DONE".equals(event.getStatus()) && TransactionSynchronizationManager.isActualTransactionActive()) {
            afterCommit(() -> {
                try {
                    waiterPush.completed(event);
                } catch (RuntimeException unavailable) {
                    log.warn("Push unavailable for completed kitchen item");
                }
            });
        }
        deliverLocally(event);

        // NFR-11: Nếu Redis Pub/Sub được bật và sẵn sàng, fan-out tới các instance kitchen-service khác
        if (redisPubSubEnabled && stringRedisTemplate != null) {
            try {
                String payload = objectMapper.writeValueAsString(event);
                stringRedisTemplate.convertAndSend(redisChannel, payload);
                log.debug("[KITCHEN REDIS PUBSUB] Published {} to channel {}", event.getEventType(), redisChannel);
            } catch (Exception ex) {
                log.warn("[KITCHEN REDIS PUBSUB] Redis publish failed: {}", ex.getMessage());
            }
        }
    }

    public void deliverLocally(KitchenRealtimeEvent event) {
        if (event == null || event.getTenantId() == null || event.getBranchId() == null) {
            return;
        }

        UUID tenantId = event.getTenantId();
        UUID branchId = event.getBranchId();

        // 0. Phân luồng sự kiện máy in & hàng đợi in (US-31)
        if (EVENT_PRINT_JOB_CREATED.equals(event.getEventType())
                || EVENT_PRINT_JOB_RETRIED.equals(event.getEventType())
                || EVENT_PRINT_JOB_REROUTED.equals(event.getEventType())) {
            String printJobsTopic = String.format("/topic/tenants/%s/branches/%s/print-jobs", tenantId, branchId);
            sendToTopic(printJobsTopic, event, "branch print jobs topic");
            return;
        }
        if (EVENT_PRINT_JOB_FAILED.equals(event.getEventType())
                || EVENT_PRINTER_STATUS_CHANGED.equals(event.getEventType())) {
            String printAlertsTopic = String.format("/topic/tenants/%s/branches/%s/print-alerts", tenantId, branchId);
            sendToTopic(printAlertsTopic, event, "branch print alerts topic");
            return;
        }

        // 1. Phân luồng sự kiện trạng thái món ăn (Báo hết / Mở lại món - US-12)
        if (EVENT_DISH_AVAILABILITY_CHANGED.equals(event.getEventType())) {
            String branchDishesTopic = String.format("/topic/tenants/%s/branches/%s/dishes", tenantId, branchId);
            sendToTopic(branchDishesTopic, event, "branch dishes topic");

            String branchKitchenTopic = String.format("/topic/tenants/%s/branches/%s/kitchen", tenantId, branchId);
            sendToTopic(branchKitchenTopic, event, "branch kitchen topic");
            return;
        }

        // 2. Phân luồng sự kiện vòng đời phiếu bếp (NEW_TICKET, ITEM_STATUS_CHANGED, ITEM_CANCELLED, ITEM_MODIFIED, TABLE_MOVED...)
        String branchKitchenTopic = String.format("/topic/tenants/%s/branches/%s/kitchen", tenantId, branchId);
        sendToTopic(branchKitchenTopic, event, "branch kitchen topic");
        // No order, table or item data on the waiter channel. Clients re-read authorized tickets.
        try {
            messagingTemplate.convertAndSend(branchKitchenTopic + "/refresh", "refresh");
        } catch (RuntimeException failure) {
            log.warn("Waiter refresh unavailable for branch {}", branchId);
        }

        // Gửi tới prep-area topic riêng nếu phiếu/món thuộc một khu vực chế biến cụ thể (US-10)
        if (event.getPrepAreaId() != null) {
            String prepAreaTopic = String.format("/topic/tenants/%s/branches/%s/prep-areas/%s",
                    tenantId, branchId, event.getPrepAreaId());
            sendToTopic(prepAreaTopic, event, "prep area topic");
        }
    }

    private void sendToTopic(String topic, KitchenRealtimeEvent event, String topicDesc) {
        try {
            messagingTemplate.convertAndSend(topic, event);
            log.info("[KITCHEN WS PUBLISH] Sent {} to {}: {}", event.getEventType(), topicDesc, topic);
        } catch (Exception ex) {
            log.error("[KITCHEN WS PUBLISH ERROR] Failed to send event to {} {}: {}", topicDesc, topic, ex.getMessage());
        }
    }
}
