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

    public static final String EVENT_DISH_AVAILABILITY_CHANGED = "DISH_AVAILABILITY_CHANGED";
    public static final String EVENT_PRINT_JOB_CREATED = "PRINT_JOB_CREATED";
    public static final String EVENT_PRINT_JOB_RETRIED = "PRINT_JOB_RETRIED";
    public static final String EVENT_PRINT_JOB_REROUTED = "PRINT_JOB_REROUTED";
    public static final String EVENT_PRINT_JOB_FAILED = "PRINT_JOB_FAILED";
    public static final String EVENT_PRINTER_STATUS_CHANGED = "PRINTER_STATUS_CHANGED";

    private final SimpMessagingTemplate messagingTemplate;

    public void publishEvent(KitchenRealtimeEvent event) {
        if (event == null || event.getTenantId() == null || event.getBranchId() == null) {
            log.warn("[KITCHEN WS PUBLISH] Missing tenantId or branchId in event");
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

        // 1. Phân luồng sự kiện trạng thái món ăn (Báo hết / Mở lại món)
        if (EVENT_DISH_AVAILABILITY_CHANGED.equals(event.getEventType())) {
            // Gửi tới topic dishes cho Web POS & QR real-time lock
            String branchDishesTopic = String.format("/topic/tenants/%s/branches/%s/dishes", tenantId, branchId);
            sendToTopic(branchDishesTopic, event, "branch dishes topic");

            // Gửi tới branch kitchen topic để màn hình POS/Expo KDS nhận toast thông báo (nếu có)
            String branchKitchenTopic = String.format("/topic/tenants/%s/branches/%s/kitchen", tenantId, branchId);
            sendToTopic(branchKitchenTopic, event, "branch kitchen topic");
            return;
        }

        // 2. Phân luồng sự kiện vòng đời vé bếp (NEW_TICKET, ITEM_STATUS_CHANGED, TICKET_READY, ITEM_UNDO, ITEM_SERVED...)
        // KHÔNG gửi vào dishes topic để tránh spam client chỉ quan tâm menu/món ăn.
        String branchKitchenTopic = String.format("/topic/tenants/%s/branches/%s/kitchen", tenantId, branchId);
        sendToTopic(branchKitchenTopic, event, "branch kitchen topic");

        // Gửi tới prep-area topic riêng nếu phiếu/món thuộc một khu vực chế biến cụ thể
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
