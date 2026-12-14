package com.bf.kitchen.websocket;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class KitchenEventPublisherTest {

    @Mock
    private SimpMessagingTemplate messagingTemplate;

    @InjectMocks
    private KitchenEventPublisher publisher;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID prepAreaId = UUID.randomUUID();

    @Test
    @DisplayName("Should not send any message when event is null or missing IDs")
    void publishEvent_nullOrMissingIds_shouldNotSend() {
        publisher.publishEvent(null);
        publisher.publishEvent(KitchenRealtimeEvent.builder().branchId(branchId).build());
        publisher.publishEvent(KitchenRealtimeEvent.builder().tenantId(tenantId).build());

        verify(messagingTemplate, never()).convertAndSend(anyString(), any(Object.class));
    }

    @Test
    @DisplayName("DISH_AVAILABILITY_CHANGED should publish only to dishes and kitchen topics, not prep-areas")
    void publishEvent_dishAvailabilityChanged_shouldRouteToDishesAndKitchenOnly() {
        KitchenRealtimeEvent event = KitchenRealtimeEvent.builder()
                .eventType(KitchenEventPublisher.EVENT_DISH_AVAILABILITY_CHANGED)
                .tenantId(tenantId)
                .branchId(branchId)
                .prepAreaId(prepAreaId)
                .isAvailable(false)
                .productName("Trà sữa")
                .build();

        publisher.publishEvent(event);

        String dishesTopic = String.format("/topic/tenants/%s/branches/%s/dishes", tenantId, branchId);
        String kitchenTopic = String.format("/topic/tenants/%s/branches/%s/kitchen", tenantId, branchId);
        String prepAreaTopic = String.format("/topic/tenants/%s/branches/%s/prep-areas/%s", tenantId, branchId, prepAreaId);

        verify(messagingTemplate, times(1)).convertAndSend(eq(dishesTopic), eq(event));
        verify(messagingTemplate, times(1)).convertAndSend(eq(kitchenTopic), eq(event));
        verify(messagingTemplate, never()).convertAndSend(eq(prepAreaTopic), any(Object.class));
    }

    @Test
    @DisplayName("Ticket lifecycle event with prepAreaId should publish to kitchen and prep-areas, not dishes")
    void publishEvent_ticketEventWithPrepArea_shouldRouteToKitchenAndPrepArea() {
        KitchenRealtimeEvent event = KitchenRealtimeEvent.builder()
                .eventType("NEW_TICKET")
                .tenantId(tenantId)
                .branchId(branchId)
                .prepAreaId(prepAreaId)
                .ticketId(UUID.randomUUID())
                .build();

        publisher.publishEvent(event);

        String kitchenTopic = String.format("/topic/tenants/%s/branches/%s/kitchen", tenantId, branchId);
        String prepAreaTopic = String.format("/topic/tenants/%s/branches/%s/prep-areas/%s", tenantId, branchId, prepAreaId);
        String dishesTopic = String.format("/topic/tenants/%s/branches/%s/dishes", tenantId, branchId);

        verify(messagingTemplate, times(1)).convertAndSend(eq(kitchenTopic), eq(event));
        verify(messagingTemplate, times(1)).convertAndSend(eq(prepAreaTopic), eq(event));
        verify(messagingTemplate).convertAndSend(kitchenTopic + "/refresh", "refresh");
        verify(messagingTemplate, never()).convertAndSend(eq(dishesTopic), any(Object.class));
    }

    @Test
    @DisplayName("Ticket lifecycle event without prepAreaId should publish kitchen data and a data-free refresh")
    void publishEvent_ticketEventWithoutPrepArea_shouldRouteToKitchenAndSignalRefresh() {
        KitchenRealtimeEvent event = KitchenRealtimeEvent.builder()
                .eventType("TICKET_SERVED")
                .tenantId(tenantId)
                .branchId(branchId)
                .prepAreaId(null)
                .ticketId(UUID.randomUUID())
                .build();

        publisher.publishEvent(event);

        String kitchenTopic = String.format("/topic/tenants/%s/branches/%s/kitchen", tenantId, branchId);

        verify(messagingTemplate, times(1)).convertAndSend(eq(kitchenTopic), eq(event));
        verify(messagingTemplate).convertAndSend(kitchenTopic + "/refresh", "refresh");
        verify(messagingTemplate, times(2)).convertAndSend(anyString(), any(Object.class));
    }
}
