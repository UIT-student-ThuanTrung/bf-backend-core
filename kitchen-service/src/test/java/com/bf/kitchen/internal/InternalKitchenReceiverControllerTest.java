package com.bf.kitchen.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.kitchen.entity.KitchenInbox;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.internal.controller.InternalKitchenReceiverController;
import com.bf.kitchen.mapper.KitchenTicketMapper;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.security.OrderRoutingSecurityConfig;
import com.bf.kitchen.service.KitchenTicketReceiveService;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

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

        PrepArea prepArea =
                PrepArea.builder()
                        .id(prepAreaId)
                        .tenantId(tenantId)
                        .branchId(branchId)
                        .areaCode("BEP")
                        .areaName("Bếp")
                        .build();
        when(inboxRepo.findByEventId(eventId)).thenReturn(Optional.empty());
        when(prepAreaRepo.findByIdAndBranchId(prepAreaId, branchId))
                .thenReturn(Optional.of(prepArea));

        var controller =
                new InternalKitchenReceiverController(
                        ticketRepo,
                        inboxRepo,
                        eventPublisher,
                        new KitchenTicketReceiveService(
                                ticketRepo,
                                inboxRepo,
                                prepAreaRepo,
                                eventPublisher,
                                mock(JdbcTemplate.class),
                                new KitchenTicketMapper(),
                                null,
                                null));
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String body =
                String.format(
                        "{\"eventId\":\"%s\",\"orderId\":\"%s\",\"batchId\":\"%s\",\"ticketId\":\"%s"
                            + "\",\"prepAreaId\":\"%s\",\"committedAt\":\"%s\",\"parts\":%s,\"items\":%s"
                            + "}",
                        eventId,
                        orderId,
                        batchId,
                        ticketId,
                        prepAreaId,
                        Instant.now(),
                        partsJson(),
                        itemsJson());

        mvc.perform(
                        post("/internal/kitchen/receive")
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

        PrepArea prepArea =
                PrepArea.builder()
                        .id(prepAreaId)
                        .tenantId(tenantId)
                        .branchId(branchId)
                        .areaCode("BEP")
                        .areaName("Bếp")
                        .build();
        when(inboxRepo.findByEventId(eventId)).thenReturn(Optional.empty());
        when(prepAreaRepo.findByIdAndBranchId(prepAreaId, branchId))
                .thenReturn(Optional.of(prepArea));

        var controller =
                new InternalKitchenReceiverController(
                        ticketRepo,
                        inboxRepo,
                        eventPublisher,
                        new KitchenTicketReceiveService(
                                ticketRepo,
                                inboxRepo,
                                prepAreaRepo,
                                eventPublisher,
                                mock(JdbcTemplate.class),
                                new KitchenTicketMapper(),
                                null,
                                null));
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String body =
                String.format(
                        "{\"schemaVersion\":2,\"eventId\":\"%s\",\"orderId\":\"%s\",\"batchId\":\""
                            + "%s\",\"ticketId\":\"%s\",\"prepAreaId\":\"%s\",\"committedAt\":\"%s\",\"pa"
                            + "rts\":%s,\"items\":%s,\"orderType\":\"TAKEAWAY\",\"queueNo\":\"001\",\"b"
                            + "usinessDate\":\"2026-11-20\"}",
                        eventId,
                        orderId,
                        batchId,
                        ticketId,
                        prepAreaId,
                        Instant.now(),
                        partsJson(),
                        itemsJson());

        mvc.perform(
                        post("/internal/kitchen/receive-takeaway")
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
        return new ObjectMapper()
                .writeValueAsString(
                        List.of(
                                Map.of(
                                        "partId",
                                        UUID.randomUUID(),
                                        "orderItemId",
                                        lineId,
                                        "ticketId",
                                        ticketId,
                                        "prepAreaId",
                                        prepAreaId,
                                        "quantity",
                                        1)));
    }

    private String itemsJson() throws Exception {
        return new ObjectMapper()
                .writeValueAsString(
                        List.of(
                                Map.of(
                                        "orderItemId",
                                        lineId,
                                        "quantity",
                                        1,
                                        "quote",
                                        Map.of(
                                                "prepAreaId",
                                                prepAreaId,
                                                "variantId",
                                                UUID.randomUUID()))));
    }

    @ParameterizedTest
    @ValueSource(strings = {"tableId", "tableName", "orderCode", "takeawayOrderCode", "orderId"})
    void fullContentChangesConflictWithoutSecondMutation(String field) throws Exception {
        var fixture = new ProofFixture();
        var body = fixture.body(field.equals("takeawayOrderCode"), "standard");
        fixture.send(body).andExpect(status().isOk());
        String original = fixture.stored.get().getPayloadHash();
        if (field.equals("tableId") || field.equals("orderId")) {
            body.put(field, "11111111-1111-1111-1111-111111111111");
        } else {
            body.put(field.equals("takeawayOrderCode") ? "orderCode" : field, "changed");
        }
        fixture.send(body)
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errors.errorCode").value("EVENT_CONTENT_CONFLICT"));
        fixture.assertOneMutation(original);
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
    void newProofMatchesGoldenAndUnversionedOldProofRequiresReconciliation(String name)
            throws Exception {
        var fixture = new ProofFixture();
        var body = fixture.body(name.startsWith("takeaway"), name.substring(name.indexOf('-') + 1));
        fixture.send(body).andExpect(status().isOk());
        String current = fixture.stored.get().getPayloadHash();
        assertThat(current).isEqualTo(goldenV2(name));
        assertThat(current).hasSize(46).startsWith("v2:");
        assertThat(Base64.getUrlDecoder().decode(current.substring(3))).hasSize(32);
        fixture.send(body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.durable").value(true));
        fixture.assertOneMutation(current);

        fixture.stored.get().setPayloadHash(goldenV1(name));
        fixture.send(body)
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.errors.errorCode")
                                .value("LEGACY_REPLAY_RECONCILIATION_REQUIRED"));
        fixture.assertOneMutation(goldenV1(name));
        // The old proof is identical for some distinct raw display values; mutable ticket state
        // cannot restore provenance.
        fixture.ticket.get().setOrderCode("mutated-current-state");
        fixture.ticket.get().setTableName("mutated-current-table");
        fixture.send(body)
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.errors.errorCode")
                                .value("LEGACY_REPLAY_RECONCILIATION_REQUIRED"));
        fixture.assertOneMutation(goldenV1(name));
    }

    @ParameterizedTest
    @ValueSource(strings = {"short", "hex-mismatch", "unsupported", "bad-current", "noncanonical"})
    void insufficientHistoricalProofIsNeverUpgradedOrAcknowledged(String kind) throws Exception {
        var fixture = new ProofFixture();
        var body = fixture.body(false, "standard");
        fixture.send(body).andExpect(status().isOk());
        String proof = unsupportedProof(kind);
        fixture.stored.get().setPayloadHash(proof);
        fixture.send(body)
                .andExpect(status().isConflict())
                .andExpect(
                        jsonPath("$.errors.errorCode")
                                .value("LEGACY_REPLAY_RECONCILIATION_REQUIRED"));
        fixture.assertOneMutation(proof);
    }

    @Test
    void exactVersionedReplayUsesImmutableProofBeforeLiveTargetAndIgnoresCredentialRotation()
            throws Exception {
        var fixture = new ProofFixture();
        var body = fixture.body(false, "standard");
        fixture.send(body).andExpect(status().isOk());
        String proof = fixture.stored.get().getPayloadHash();
        fixture.ticket.get().setTableName("later move");
        when(fixture.areas.findByIdAndBranchId(ProofFixture.AREA, ProofFixture.BRANCH))
                .thenThrow(new AssertionError("No live lookup on replay"));
        fixture.admit("rotated-synthetic-id");
        fixture.send(body)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.durable").value(true));
        fixture.assertOneMutation(proof);
    }

    @Test
    void unknownWireExtensionDoesNotBecomeAcceptedContent() throws Exception {
        var fixture = new ProofFixture();
        var body = fixture.body(false, "standard");
        fixture.send(body).andExpect(status().isOk());
        String proof = fixture.stored.get().getPayloadHash();
        body.put("ignoredFutureExtension", "ignored");
        fixture.send(body).andExpect(status().isOk());
        fixture.assertOneMutation(proof);
    }

    @AfterEach
    void clearSyntheticProofAdmission() {
        SecurityContextHolder.clearContext();
    }

    private static String unsupportedProof(String kind) {
        return switch (kind) {
            case "short" -> "CANCEL_ITEM:historical";
            case "hex-mismatch" -> "0".repeat(64);
            case "unsupported" -> "v3:" + "A".repeat(43);
            case "bad-current" -> "v2:invalid";
            default -> "v2:" + "A".repeat(42) + "B";
        };
    }

    private static final String GOLDEN_BODY =
            """
            {
              "eventId": "00000000-0000-0000-0000-000000000003",
              "orderId": "00000000-0000-0000-0000-000000000004",
              "batchId": "00000000-0000-0000-0000-000000000005",
              "ticketId": "00000000-0000-0000-0000-000000000006",
              "prepAreaId": "00000000-0000-0000-0000-000000000007",
              "committedAt": "2026-12-04T00:00:00Z",
              "parts": [
                {
                  "partId": "00000000-0000-0000-0000-000000000008",
                  "orderItemId": "00000000-0000-0000-0000-000000000009",
                  "ticketId": "00000000-0000-0000-0000-000000000006",
                  "quantity": 1,
                  "references": {
                    "version": 1
                  },
                  "committedAt": "2026-12-04T00:00:00Z",
                  "prepAreaId": "00000000-0000-0000-0000-000000000007"
                }
              ],
              "items": [
                {
                  "orderItemId": "00000000-0000-0000-0000-000000000009",
                  "quote": {
                    "productName": "Soup",
                    "variantId": "00000000-0000-0000-0000-000000000010",
                    "prepAreaId": "00000000-0000-0000-0000-000000000007",
                    "options": [
                      {
                        "optionName": "Hot",
                        "optionGroupName": "Temperature"
                      }
                    ]
                  },
                  "quantity": 1,
                  "note": "note",
                  "progress": "QUEUED",
                  "addedAt": "2026-12-04T00:00:00Z",
                  "status": "QUEUED",
                  "createdBy": "00000000-0000-0000-0000-000000000012",
                  "createdAt": "2026-12-04T00:00:00Z"
                }
              ],
              "tableId": "00000000-0000-0000-0000-000000000011",
              "tableName": "Table A",
              "orderCode": "ORD-A"
            }
            """;

    private static String goldenV1(String name) {
        return switch (name) {
            case "dine-blank" -> "ea8048293ccaa9cc25d494ee0d4a1dd46e7e82bfd9544dd92aa5d273eaeca158";
            case "dine-null" -> "ea8048293ccaa9cc25d494ee0d4a1dd46e7e82bfd9544dd92aa5d273eaeca158";
            case "dine-standard" ->
                    "ea8048293ccaa9cc25d494ee0d4a1dd46e7e82bfd9544dd92aa5d273eaeca158";
            case "takeaway-blank" ->
                    "abfeabcda98b25d6b4beed18f6ccfac8cbd2fa61d229c39fef3dd34bf6cca75d";
            case "takeaway-null" ->
                    "abfeabcda98b25d6b4beed18f6ccfac8cbd2fa61d229c39fef3dd34bf6cca75d";
            case "takeaway-standard" ->
                    "abfeabcda98b25d6b4beed18f6ccfac8cbd2fa61d229c39fef3dd34bf6cca75d";
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static String goldenV2(String name) {
        return switch (name) {
            case "dine-blank" -> "v2:2256Bb9HQmzefqxlfXKd8PhWywGHlnj13V7e_niv62Q";
            case "dine-null" -> "v2:o-k8sEL12mB2qfUv5YI39EoSbDaKZt938W3LlWAikms";
            case "dine-standard" -> "v2:IJ71q1LwohAJNOBiXKMq1Dyh15GU3baV4CksZ5bBNQY";
            case "takeaway-blank" -> "v2:vavtKu6lFE3WkZiyVnqBwq5Rm8jgSbWKOP2ACq3MXXU";
            case "takeaway-null" -> "v2:cTdxDFMWXbIlbW9gBvDZ_2UIY5QewyVggfVPiyY_6WU";
            case "takeaway-standard" -> "v2:CGEW4q2tR3KxI2L6dmqAKdHbIckGiQr6DLlA8cEi1Zo";
            default -> throw new IllegalArgumentException(name);
        };
    }

    private static final class ProofFixture {
        static final UUID TENANT = new UUID(0, 1), BRANCH = new UUID(0, 2), AREA = new UUID(0, 7);
        final KitchenTicketRepository tickets = mock(KitchenTicketRepository.class);
        final KitchenInboxRepository inboxes = mock(KitchenInboxRepository.class);
        final PrepAreaRepository areas = mock(PrepAreaRepository.class);
        final KitchenEventPublisher publisher = mock(KitchenEventPublisher.class);
        final AtomicReference<KitchenInbox> stored = new AtomicReference<>();
        final AtomicReference<KitchenTicket> ticket = new AtomicReference<>();
        final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
        final MockMvc mvc;

        ProofFixture() {
            admit("synthetic-proof-fixture");
            when(inboxes.findByEventId(any()))
                    .thenAnswer(call -> Optional.ofNullable(stored.get()));
            when(inboxes.save(any()))
                    .thenAnswer(
                            call -> {
                                stored.set(call.getArgument(0));
                                return stored.get();
                            });
            when(tickets.save(any()))
                    .thenAnswer(
                            call -> {
                                ticket.set(call.getArgument(0));
                                return ticket.get();
                            });
            when(areas.findByIdAndBranchId(AREA, BRANCH))
                    .thenReturn(
                            Optional.of(
                                    PrepArea.builder()
                                            .id(AREA)
                                            .tenantId(TENANT)
                                            .branchId(BRANCH)
                                            .areaCode("QA")
                                            .areaName("QA")
                                            .build()));
            var controller =
                    new InternalKitchenReceiverController(
                            tickets,
                            inboxes,
                            publisher,
                            new KitchenTicketReceiveService(
                                    tickets,
                                    inboxes,
                                    areas,
                                    publisher,
                                    mock(JdbcTemplate.class),
                                    new KitchenTicketMapper(),
                                    null,
                                    null));
            mvc = MockMvcBuilders.standaloneSetup(controller).build();
        }

        void admit(String credentialId) {
            var principal =
                    new OrderRoutingSecurityConfig.ServicePrincipal(
                            "order-service",
                            TENANT,
                            BRANCH,
                            credentialId,
                            Set.of(
                                    "KITCHEN_TICKET_RECEIVE_DINE_IN",
                                    "KITCHEN_TICKET_RECEIVE_TAKEAWAY"));
            SecurityContextHolder.getContext()
                    .setAuthentication(
                            new UsernamePasswordAuthenticationToken(principal, null, List.of()));
        }

        ObjectNode body(boolean takeaway, String display) throws Exception {
            var body = (ObjectNode) json.readTree(GOLDEN_BODY);
            if (takeaway) {
                body.remove(List.of("tableId", "tableName"));
                body.put("schemaVersion", 2)
                        .put("orderType", "TAKEAWAY")
                        .put("queueNo", "001")
                        .put("businessDate", "2026-12-04");
            }
            if (display.equals("null")) {
                body.putNull("orderCode");
                if (!takeaway) {
                    body.putNull("tableId");
                    body.putNull("tableName");
                }
            } else if (display.equals("blank")) {
                body.put("orderCode", "");
                if (!takeaway) {
                    body.put("tableName", "");
                }
            }
            return body;
        }

        ResultActions send(ObjectNode body) throws Exception {
            String path =
                    body.has("schemaVersion")
                            ? "/internal/kitchen/receive-takeaway"
                            : "/internal/kitchen/receive";
            return mvc.perform(
                    post(path)
                            .header("X-Tenant-Id", TENANT)
                            .header("X-Branch-Id", BRANCH)
                            .contentType("application/json")
                            .content(json.writeValueAsBytes(body)));
        }

        void assertOneMutation(String proof) {
            assertThat(stored.get().getPayloadHash()).isEqualTo(proof);
            verify(tickets, times(1)).save(any());
            verify(inboxes, times(1)).save(any());
            verify(areas, times(1)).findByIdAndBranchId(AREA, BRANCH);
            verifyNoInteractions(publisher);
        }
    }
}
