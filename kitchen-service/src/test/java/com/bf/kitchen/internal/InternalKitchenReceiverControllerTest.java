package com.bf.kitchen.internal;

import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.internal.controller.InternalKitchenReceiverController;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Optional;
import java.util.List;
import java.util.Map;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.UUID;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.ArgumentMatchers.any;
import org.springframework.jdbc.core.JdbcTemplate;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalKitchenReceiverControllerTest {

    private final String secret = "kitchen-secret-test";
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID eventId = UUID.randomUUID();
    private final UUID orderId = UUID.randomUUID();
    private final UUID batchId = UUID.randomUUID();
    private final UUID ticketId = UUID.randomUUID();
    private final UUID prepAreaId = UUID.randomUUID();

    @Test
    void receiveTicketSucceedsWithDurableAck() throws Exception {
        var ticketRepo = mock(KitchenTicketRepository.class);
        var inboxRepo = mock(KitchenInboxRepository.class);
        var prepAreaRepo = mock(PrepAreaRepository.class);
        var eventPublisher = mock(KitchenEventPublisher.class);

        PrepArea prepArea = PrepArea.builder().id(prepAreaId).tenantId(tenantId).branchId(branchId).areaCode("BEP").areaName("Bếp").build();
        when(inboxRepo.findByEventId(eventId)).thenReturn(Optional.empty());
        when(prepAreaRepo.findByIdAndBranchId(prepAreaId, branchId)).thenReturn(Optional.of(prepArea));

        var controller = new InternalKitchenReceiverController(ticketRepo, inboxRepo, prepAreaRepo, eventPublisher, mock(JdbcTemplate.class));
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String body = String.format(
                "{\"eventId\":\"%s\",\"orderId\":\"%s\",\"batchId\":\"%s\",\"ticketId\":\"%s\",\"prepAreaId\":\"%s\",\"committedAt\":\"%s\",\"parts\":%s,\"items\":%s}",
                eventId, orderId, batchId, ticketId, prepAreaId, Instant.now(), partsJson(), itemsJson()
        );

        mvc.perform(post("/internal/kitchen/receive")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.data.durable").value(true));

        verify(ticketRepo).save(any());
        verify(inboxRepo).save(any());
        verifyNoInteractions(eventPublisher); // Standalone invocation has no committed transaction.
    }

    @Test
    void receiveTakeawaySucceedsWithDurableAck() throws Exception {
        var ticketRepo = mock(KitchenTicketRepository.class);
        var inboxRepo = mock(KitchenInboxRepository.class);
        var prepAreaRepo = mock(PrepAreaRepository.class);
        var eventPublisher = mock(KitchenEventPublisher.class);

        PrepArea prepArea = PrepArea.builder().id(prepAreaId).tenantId(tenantId).branchId(branchId).areaCode("BEP").areaName("Bếp").build();
        when(inboxRepo.findByEventId(eventId)).thenReturn(Optional.empty());
        when(prepAreaRepo.findByIdAndBranchId(prepAreaId, branchId)).thenReturn(Optional.of(prepArea));

        var controller = new InternalKitchenReceiverController(ticketRepo, inboxRepo, prepAreaRepo, eventPublisher, mock(JdbcTemplate.class));
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String body = String.format(
                "{\"schemaVersion\":2,\"eventId\":\"%s\",\"orderId\":\"%s\",\"batchId\":\"%s\",\"ticketId\":\"%s\",\"prepAreaId\":\"%s\",\"committedAt\":\"%s\",\"parts\":%s,\"items\":%s,\"orderType\":\"TAKEAWAY\",\"queueNo\":\"001\",\"businessDate\":\"2026-11-20\"}",
                eventId, orderId, batchId, ticketId, prepAreaId, Instant.now(), partsJson(), itemsJson()
        );

        mvc.perform(post("/internal/kitchen/receive-takeaway")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.data.durable").value(true));

        verify(ticketRepo).save(any());
        verify(inboxRepo).save(any());
        verifyNoInteractions(eventPublisher); // Standalone invocation has no committed transaction.
    }
    private final UUID lineId = UUID.randomUUID();
    private String partsJson() throws Exception {
        return new ObjectMapper().writeValueAsString(List.of(Map.of("partId", UUID.randomUUID(), "orderItemId", lineId,
                "ticketId", ticketId, "prepAreaId", prepAreaId, "quantity", 1)));
    }
    private String itemsJson() throws Exception {
        return new ObjectMapper().writeValueAsString(List.of(Map.of("orderItemId", lineId, "quantity", 1,
                "quote", Map.of("prepAreaId", prepAreaId, "variantId", UUID.randomUUID()))));
    }
}
