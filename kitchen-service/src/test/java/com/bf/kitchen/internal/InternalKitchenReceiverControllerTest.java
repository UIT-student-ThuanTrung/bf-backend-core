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
import java.util.UUID;

import static org.mockito.Mockito.*;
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

        var controller = new InternalKitchenReceiverController(ticketRepo, inboxRepo, prepAreaRepo, eventPublisher);
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String body = String.format(
                "{\"eventId\":\"%s\",\"orderId\":\"%s\",\"batchId\":\"%s\",\"ticketId\":\"%s\",\"prepAreaId\":\"%s\",\"committedAt\":\"%s\",\"parts\":[],\"items\":[]}",
                eventId, orderId, batchId, ticketId, prepAreaId, Instant.now()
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
        verify(eventPublisher).publishEvent(any());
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

        var controller = new InternalKitchenReceiverController(ticketRepo, inboxRepo, prepAreaRepo, eventPublisher);
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String body = String.format(
                "{\"schemaVersion\":2,\"eventId\":\"%s\",\"orderId\":\"%s\",\"batchId\":\"%s\",\"ticketId\":\"%s\",\"prepAreaId\":\"%s\",\"committedAt\":\"%s\",\"parts\":[],\"items\":[],\"orderType\":\"TAKEAWAY\",\"queueNo\":\"001\",\"businessDate\":\"2026-11-20\"}",
                eventId, orderId, batchId, ticketId, prepAreaId, Instant.now()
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
        verify(eventPublisher).publishEvent(any());
    }
}
