package com.bf.table.service;

import com.bf.table.dto.event.TableLockEvent;
import com.bf.table.dto.event.TableStatusChangedMessage;
import com.bf.table.dto.event.TableUnlockEvent;
import com.bf.table.dto.response.DiningTableResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class TableRealtimePublisher {

    private final SimpMessagingTemplate messagingTemplate;

    public void broadcastTableChange(UUID tenantId, UUID branchId, DiningTableResponse tableData) {
        if (tenantId == null || branchId == null || tableData == null) {
            log.warn("[STOMP PUBLISH] Skipped broadcast: missing tenantId, branchId or tableData");
            return;
        }

        String destination = String.format("/topic/tenants/%s/branches/%s/tables", tenantId, branchId);
        TableStatusChangedMessage message = TableStatusChangedMessage.of(tenantId, branchId, tableData);

        try {
            messagingTemplate.convertAndSend(destination, message);
            log.info("[STOMP PUBLISH] Broadcasted table change for table {} ({}) to {}",
                    tableData.tableCode(), tableData.status(), destination);
        } catch (Exception ex) {
            log.error("[STOMP PUBLISH] Failed to broadcast message to {}: {}", destination, ex.getMessage(), ex);
        }
    }

    public void broadcastTableLocked(UUID tenantId, UUID branchId, UUID tableId, String lockedBy) {
        String destination = String.format("/topic/tenants/%s/branches/%s/tables", tenantId, branchId);
        TableLockEvent event = TableLockEvent.of(branchId, tableId, lockedBy);
        messagingTemplate.convertAndSend(destination, event);
        log.info("[STOMP PUBLISH] Broadcasted table lock on {} by {} to {}", tableId, lockedBy, destination);
    }

    public void broadcastTableUnlocked(UUID tenantId, UUID branchId, UUID tableId) {
        String destination = String.format("/topic/tenants/%s/branches/%s/tables", tenantId, branchId);
        TableUnlockEvent event = TableUnlockEvent.of(branchId, tableId);
        messagingTemplate.convertAndSend(destination, event);
        log.info("[STOMP PUBLISH] Broadcasted table unlock on {} to {}", tableId, destination);
    }
}
