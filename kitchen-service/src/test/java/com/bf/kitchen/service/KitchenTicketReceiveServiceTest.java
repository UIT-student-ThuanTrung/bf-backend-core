package com.bf.kitchen.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.bf.kitchen.entity.KitchenInbox;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.mapper.KitchenTicketMapper;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.KitchenTicketReceiveService.Admission;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveCommand;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveItem;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceivePart;
import com.bf.kitchen.service.KitchenTicketReceiveService.ReceiveRejected;
import com.bf.kitchen.service.KitchenTicketReceiveService.Rejection;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.lang.reflect.RecordComponent;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

class KitchenTicketReceiveServiceTest {
    private static final ObjectMapper JSON =
            new ObjectMapper()
                    .findAndRegisterModules()
                    .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);

    @AfterEach
    void clearSynchronization() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "orderId",
                "batchId",
                "ticketId",
                "prepAreaId",
                "tableId",
                "tableName",
                "orderCode",
                "tenantId",
                "branchId",
                "orderType",
                "queueNo",
                "businessDate",
                "committedAt",
                "schemaVersion",
                "advertisedOrderType",
                "part.partId",
                "part.orderItemId",
                "part.ticketId",
                "part.quantity",
                "part.references",
                "part.committedAt",
                "part.prepAreaId",
                "item.orderItemId",
                "item.quote",
                "item.quantity",
                "item.note",
                "item.progress",
                "item.addedAt",
                "item.status",
                "item.createdBy",
                "item.createdAt"
            })
    void everyAcceptedComponentParticipatesInReplayProof(String field) throws Exception {
        var fixture = new Fixture();
        ReceiveCommand original = fixture.command();
        fixture.service.receive(original);
        String proof = fixture.stored.get().getPayloadHash();
        ObjectNode changed = JSON.valueToTree(original);
        String key = field;
        ObjectNode target = changed;
        if (field.startsWith("part.")) {
            target = (ObjectNode) changed.path("parts").get(0);
            key = field.substring(5);
        }
        if (field.startsWith("item.")) {
            target = (ObjectNode) changed.path("items").get(0);
            key = field.substring(5);
        }
        if (key.endsWith("Id") || key.equals("createdBy")) {
            target.put(key, new UUID(1, 99).toString());
        } else if (List.of("quantity", "schemaVersion").contains(key)) {
            target.put(key, 2);
        } else if (List.of("committedAt", "addedAt", "createdAt").contains(key)) {
            target.put(key, "2026-12-04T01:00:00Z");
        } else if (key.equals("businessDate")) {
            target.put(key, "2026-12-05");
        } else if (key.equals("quote") || key.equals("references")) {
            target.putObject(key).put("changed", true);
        } else {
            target.put(key, "changed");
        }
        ReceiveCommand supplied = JSON.treeToValue(changed, ReceiveCommand.class);
        assertThatThrownBy(() -> fixture.service.receive(supplied))
                .isInstanceOf(ReceiveRejected.class)
                .hasMessage(Rejection.EVENT_CONTENT_CONFLICT.name());
        fixture.assertSingleReceipt(proof);
    }

    @Test
    void lockPrecedesInboxAndEveryWriteAndUsesOriginalGlobalEventKey() {
        var fixture = new Fixture();
        ReceiveCommand command = fixture.command();
        var receipt = fixture.service.receive(command);
        var calls = inOrder(fixture.jdbc, fixture.inboxes, fixture.areas, fixture.tickets);
        calls.verify(fixture.jdbc)
                .queryForObject(
                        "select pg_advisory_xact_lock(?)",
                        Object.class,
                        command.eventId().getMostSignificantBits()
                                ^ command.eventId().getLeastSignificantBits());
        calls.verify(fixture.inboxes).findByEventId(command.eventId());
        calls.verify(fixture.areas).findByIdAndBranchId(command.prepAreaId(), command.branchId());
        calls.verify(fixture.tickets).save(any());
        calls.verify(fixture.inboxes).save(any());
        assertThat(receipt.eventId()).isEqualTo(command.eventId());
        assertThat(receipt.durable()).isTrue();
        verifyNoInteractions(fixture.publisher);
    }

    @Test
    void independentEventIdentityProducesDistinctProofAndNotReplay() {
        var fixture = new Fixture();
        ReceiveCommand command = fixture.command();
        fixture.service.receive(command);
        String proof = fixture.stored.get().getPayloadHash();
        ObjectNode changed = JSON.valueToTree(command);
        changed.put("eventId", new UUID(1, 2).toString())
                .put("ticketId", new UUID(1, 3).toString());
        ((ObjectNode) changed.path("parts").get(0)).put("ticketId", new UUID(1, 3).toString());
        var next = fixture.service.receive(JSON.convertValue(changed, ReceiveCommand.class));
        assertThat(next.eventId()).isEqualTo(new UUID(1, 2));
        assertThat(fixture.stored.get().getPayloadHash()).isNotEqualTo(proof);
        verify(fixture.tickets, times(2)).save(any());
    }

    @Test
    void serviceAdmissionNeverUsesLegacyDefaultStationFallback() {
        var fixture = new Fixture();
        when(fixture.areas.findByIdAndBranchId(any(), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> fixture.service.receive(fixture.command()))
                .isInstanceOf(ReceiveRejected.class)
                .hasMessage(Rejection.ROUTING_NOT_CONFIGURED.name());
        verify(fixture.areas, never()).findByBranchIdAndIsDefaultTrueAndIsActiveTrue(any());
        verify(fixture.tickets, never()).save(any());
        verify(fixture.inboxes, never()).save(any());
        verifyNoInteractions(fixture.publisher);
    }

    @Test
    void validVersionedReplayPrecedesStationLookupAndDoesNotPublishAgain() {
        var fixture = new Fixture();
        fixture.service.receive(fixture.command());
        String proof = fixture.stored.get().getPayloadHash();
        when(fixture.areas.findByIdAndBranchId(any(), any()))
                .thenThrow(new AssertionError("No lookup on replay"));
        assertThat(fixture.service.receive(fixture.command()).durable()).isTrue();
        fixture.assertSingleReceipt(proof);
    }

    @Test
    void mapOrderingIsCanonicalButListOrderingRetainsExistingSemantics() throws Exception {
        var fixture = new Fixture();
        fixture.service.receive(fixture.command());
        String proof = fixture.stored.get().getPayloadHash();
        ObjectNode tree = JSON.valueToTree(fixture.command());
        ((ObjectNode) tree.path("items").get(0))
                .set(
                        "quote",
                        JSON.readTree(
                                "{\"productName\":\"Soup\",\"prepAreaId\":\"00000000-0000-0000-0000-000000000007\","
                                    + "\"variantId\":\"00000000-0000-0000-0000-000000000010\"}"));
        assertThat(fixture.service.receive(JSON.treeToValue(tree, ReceiveCommand.class)).durable())
                .isTrue();
        fixture.assertSingleReceipt(proof);
        // Existing array order is accepted content; adding a second part cannot disappear through
        // canonicalization.
        tree.withArray("parts").add(tree.path("parts").get(0).deepCopy());
        assertThatThrownBy(
                        () -> fixture.service.receive(JSON.treeToValue(tree, ReceiveCommand.class)))
                .hasMessage(Rejection.EVENT_CONTENT_CONFLICT.name());
    }

    @Test
    void applicationHasNoHttpAuthorityAndModelsCoverEveryBoundPartAndItemProperty() {
        assertThat(
                        Arrays.stream(ReceivePart.class.getRecordComponents())
                                .map(RecordComponent::getName))
                .containsExactly(
                        "partId",
                        "orderItemId",
                        "ticketId",
                        "quantity",
                        "references",
                        "committedAt",
                        "prepAreaId");
        assertThat(
                        Arrays.stream(ReceiveItem.class.getRecordComponents())
                                .map(RecordComponent::getName))
                .containsExactly(
                        "orderItemId",
                        "quote",
                        "quantity",
                        "note",
                        "progress",
                        "addedAt",
                        "status",
                        "createdBy",
                        "createdAt");
        assertThat(Arrays.stream(Rejection.values()).map(Enum::name))
                .containsExactly(
                        "INVALID_RECEIPT",
                        "EVENT_CONTENT_CONFLICT",
                        "LEGACY_REPLAY_RECONCILIATION_REQUIRED",
                        "ROUTING_NOT_CONFIGURED");
    }

    @Test
    void publicationIsDeferredAndRetainsFallbackSnapshot() {
        var fixture = new Fixture();
        when(fixture.health.isStationOnline(any(), any(), any())).thenReturn(false);
        TransactionSynchronizationManager.initSynchronization();
        fixture.service.receive(fixture.command());
        verifyNoInteractions(fixture.publisher);
        var callbacks = TransactionSynchronizationManager.getSynchronizations();
        assertThat(callbacks).hasSize(1);
        callbacks.getFirst().afterCommit();
        var events = ArgumentCaptor.forClass(KitchenRealtimeEvent.class);
        verify(fixture.publisher, times(2)).publishEvent(events.capture());
        assertThat(events.getAllValues())
                .extracting(KitchenRealtimeEvent::getEventType)
                .containsExactly("NEW_TICKET", "KDS_FALLBACK_PRINT_REQUIRED");
        assertThat(events.getAllValues())
                .allSatisfy(
                        event -> {
                            assertThat(event.getTicketId()).isEqualTo(fixture.command().ticketId());
                            assertThat(event.getTicket()).isNotNull();
                        });
        fixture.service.receive(fixture.command());
        assertThat(TransactionSynchronizationManager.getSynchronizations()).hasSize(1);
        verify(fixture.publisher, times(2)).publishEvent(any());
    }

    @ParameterizedTest
    @ValueSource(
            strings = {
                "dine-standard",
                "dine-null",
                "dine-blank",
                "takeaway-standard",
                "takeaway-null",
                "takeaway-blank"
            })
    void displayAndItemProjectionMatchesSealedBaseline(String name) throws Exception {
        var fixture = new Fixture();
        ObjectNode tree = JSON.valueToTree(fixture.command());
        boolean takeaway = name.startsWith("takeaway");
        if (takeaway) {
            tree.put("orderType", "TAKEAWAY")
                    .put("advertisedOrderType", "TAKEAWAY")
                    .put("schemaVersion", 2)
                    .put("queueNo", "001")
                    .put("businessDate", "2026-12-04");
            tree.putNull("tableId");
            tree.putNull("tableName");
        }
        if (name.endsWith("null")) {
            tree.putNull("orderCode");
            tree.putNull("tableId");
            tree.putNull("tableName");
        } else if (name.endsWith("blank")) {
            tree.put("orderCode", "");
            if (!takeaway) {
                tree.put("tableName", "");
            }
        }
        ReceiveCommand command = JSON.treeToValue(tree, ReceiveCommand.class);
        fixture.service.receive(command);
        var capture = ArgumentCaptor.forClass(KitchenTicket.class);
        verify(fixture.tickets).save(capture.capture());
        KitchenTicket ticket = capture.getValue();
        assertThat(ticket.getOrderCode())
                .isEqualTo(name.endsWith("standard") ? "ORD-A" : "ORD-00000000");
        assertThat(ticket.getTableId()).isEqualTo(command.tableId());
        String tableName =
                takeaway || name.endsWith("null")
                        ? null
                        : name.endsWith("blank") ? "Bàn 000000" : "Table A";
        assertThat(ticket.getTableName()).isEqualTo(tableName);
        assertThat(ticket.getTicketNumber()).isEqualTo(takeaway ? "#M-001" : "#B-000000");
        assertThat(ticket.getItems()).hasSize(1);
        var item = ticket.getItems().getFirst();
        assertThat(item.getProductName()).isEqualTo("Soup");
        assertThat(item.getQuantity()).isEqualTo(1);
        assertThat(item.getNote()).isEqualTo("note");
        assertThat(item.getReferencesJson()).isEqualTo("{\"version\":1}");
    }

    private static final class Fixture {
        final KitchenTicketRepository tickets = mock(KitchenTicketRepository.class);
        final KitchenInboxRepository inboxes = mock(KitchenInboxRepository.class);
        final PrepAreaRepository areas = mock(PrepAreaRepository.class);
        final KitchenEventPublisher publisher = mock(KitchenEventPublisher.class);
        final JdbcTemplate jdbc = mock(JdbcTemplate.class);
        final KdsStationHealthService health = mock(KdsStationHealthService.class);
        final AtomicReference<KitchenInbox> stored = new AtomicReference<>();
        final KitchenTicketReceiveService service;

        Fixture() {
            when(inboxes.findByEventId(any()))
                    .thenAnswer(
                            call ->
                                    Optional.ofNullable(stored.get())
                                            .filter(
                                                    value ->
                                                            value.getEventId()
                                                                    .equals(call.getArgument(0))));
            when(inboxes.save(any()))
                    .thenAnswer(
                            call -> {
                                stored.set(call.getArgument(0));
                                return stored.get();
                            });
            when(tickets.save(any())).thenAnswer(call -> call.getArgument(0));
            when(areas.findByIdAndBranchId(new UUID(0, 7), new UUID(0, 2)))
                    .thenReturn(
                            Optional.of(
                                    PrepArea.builder()
                                            .id(new UUID(0, 7))
                                            .tenantId(new UUID(0, 1))
                                            .branchId(new UUID(0, 2))
                                            .areaCode("QA")
                                            .areaName("QA")
                                            .build()));
            when(health.isStationOnline(any(), any(), any())).thenReturn(true);
            service =
                    new KitchenTicketReceiveService(
                            tickets,
                            inboxes,
                            areas,
                            publisher,
                            jdbc,
                            new KitchenTicketMapper(),
                            health,
                            null);
        }

        ReceiveCommand command() {
            Instant instant = Instant.parse("2026-12-04T00:00:00Z");
            return new ReceiveCommand(
                    new UUID(0, 3),
                    new UUID(0, 4),
                    new UUID(0, 5),
                    new UUID(0, 6),
                    new UUID(0, 7),
                    "DINE_IN",
                    new UUID(0, 11),
                    "Table A",
                    null,
                    null,
                    "ORD-A",
                    new UUID(0, 1),
                    new UUID(0, 2),
                    List.of(
                            new ReceivePart(
                                    new UUID(0, 8),
                                    new UUID(0, 9),
                                    new UUID(0, 6),
                                    1,
                                    Map.of("version", 1),
                                    instant,
                                    new UUID(0, 7))),
                    List.of(
                            new ReceiveItem(
                                    new UUID(0, 9),
                                    Map.of(
                                            "variantId",
                                            "00000000-0000-0000-0000-000000000010",
                                            "prepAreaId",
                                            new UUID(0, 7).toString(),
                                            "productName",
                                            "Soup"),
                                    1,
                                    "note",
                                    "QUEUED",
                                    instant,
                                    "QUEUED",
                                    new UUID(0, 12),
                                    instant)),
                    instant,
                    0,
                    "DINE_IN",
                    Admission.SERVICE);
        }

        void assertSingleReceipt(String proof) {
            assertThat(stored.get().getPayloadHash()).isEqualTo(proof);
            verify(tickets, times(1)).save(any());
            verify(inboxes, times(1)).save(any());
            verify(areas, times(1)).findByIdAndBranchId(any(), any());
            verifyNoInteractions(publisher);
        }
    }
}
