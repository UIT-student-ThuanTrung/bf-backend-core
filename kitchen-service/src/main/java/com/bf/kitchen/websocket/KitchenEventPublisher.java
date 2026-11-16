package com.bf.kitchen.websocket;

import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.util.UUID;

@Component
@RequiredArgsConstructor
@Slf4j
public class KitchenEventPublisher {

    private final SimpMessagingTemplate messagingTemplate;

    public void publishEvent(KitchenRealtimeEvent event) {
        if (event == null || event.getTenantId() == null || event.getBranchId() == null) {
            log.warn("[KITCHEN WS PUBLISH] Missing tenantId or branchId in event");
            return;
        }

        UUID tenantId = event.getTenantId();
        UUID branchId = event.getBranchId();

        // 1. Publish to branch-level kitchen topic (watched by Web POS and all KDS)
        String branchTopic = String.format("/topic/tenants/%s/branches/%s/kitchen", tenantId, branchId);
        try {
            messagingTemplate.convertAndSend(branchTopic, event);
            log.info("[KITCHEN WS PUBLISH] Sent {} to branch topic: {}", event.getEventType(), branchTopic);
        } catch (Exception ex) {
            log.error("[KITCHEN WS PUBLISH ERROR] Failed to send event to branch topic {}: {}", branchTopic, ex.getMessage());
        }

        // 2. Publish to specific prep-area topic if prepAreaId is present
        if (event.getPrepAreaId() != null) {
            String prepAreaTopic = String.format("/topic/tenants/%s/branches/%s/prep-areas/%s",
                    tenantId, branchId, event.getPrepAreaId());
            try {
                messagingTemplate.convertAndSend(prepAreaTopic, event);
                log.info("[KITCHEN WS PUBLISH] Sent {} to prep area topic: {}", event.getEventType(), prepAreaTopic);
            } catch (Exception ex) {
                log.error("[KITCHEN WS PUBLISH ERROR] Failed to send event to prep area topic {}: {}", prepAreaTopic, ex.getMessage());
            }
        }
    }
}
