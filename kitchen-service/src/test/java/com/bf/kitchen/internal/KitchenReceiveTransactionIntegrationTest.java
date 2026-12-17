package com.bf.kitchen.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.bf.kitchen.client.CatalogIntegrationClient;
import com.bf.kitchen.client.OrderIntegrationClient;
import com.bf.kitchen.dto.request.MoveTableKitchenDto;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.print.entity.BranchPrinter;
import com.bf.kitchen.print.enums.PrinterRole;
import com.bf.kitchen.internal.controller.InternalKitchenReceiverController;
import com.bf.kitchen.mapper.KitchenTicketMapper;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.service.KdsStationHealthService;
import com.bf.kitchen.service.KitchenTicketReceiveService;
import com.bf.kitchen.service.KitchenTicketUpdateService;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import jakarta.persistence.EntityManager;

import org.hibernate.Session;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.context.WebApplicationContext;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.sql.Connection;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.sql.DataSource;

/**
 * Actual Spring/security/H2 commit proof; PostgreSQL concurrency and real HTTP are verified
 * separately by provider gates.
 */
@SpringBootTest(properties = {
        "kitchen.auto-print.printers=00000000-0000-0007-0000-000000000003",
        "spring.jpa.open-in-view=false", "spring.jpa.show-sql=false"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class KitchenReceiveTransactionIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper().findAndRegisterModules();
    private static final UUID TENANT = new UUID(7, 1), BRANCH = new UUID(7, 2);
    private static final String TOKEN = token(), OTHER_PURPOSE = token();
    private static final Path DIRECTORY = directory(), GRANTS = DIRECTORY.resolve("grants.json");
    private static final String LEGACY = "ar15-order-test-only";

    @Autowired WebApplicationContext context;

    private boolean failPrinting;
    private static final UUID PRINTER = new UUID(7, 3);

    @Test
    void confirmedTicketPrintsOnceOnlyForEnabledAreaAndOnlyAfterCommit() throws Exception {
        TenantContextHolder.setTenantId(TENANT);
        TenantContextHolder.setBranchId(BRANCH);
        new TransactionTemplate(transactionManager).executeWithoutResult(tx -> {
            var printer = BranchPrinter.builder()
                    .tenantId(TENANT).branchId(BRANCH).prepAreaId(area)
                    .name("Kitchen fixture").role(PrinterRole.KITCHEN).build();
            entities.persist(printer);
            entities.flush();
            jdbc.update("update branch_printers set id=? where id=?", PRINTER, printer.getId());
        });
        TenantContextHolder.clear();
        var body = body(false);
        UUID event = UUID.fromString(body.path("eventId").asText());
        UUID ticket = UUID.fromString(body.path("ticketId").asText());
        assertAck(mvc.perform(request(body, TOKEN)).andReturn(), event);
        assertAck(mvc.perform(request(body, TOKEN)).andReturn(), event);
        String query = "select reference_id from print_jobs where printer_id=?";
        assertThat(jdbc.queryForList(query, UUID.class, PRINTER)).containsExactly(ticket);
        var rejected = body(false);
        abortCommit = true;
        mvc.perform(request(rejected, TOKEN)).andReturn();
        abortCommit = false;
        assertThat(jdbc.queryForList(query, UUID.class, PRINTER)).containsExactly(ticket);
        failPrinting = true;
        var failed = body(false);
        UUID failedEvent = UUID.fromString(failed.path("eventId").asText());
        assertAck(mvc.perform(request(failed, TOKEN)).andReturn(), failedEvent);
        failPrinting = false;
        assertAck(mvc.perform(request(failed, TOKEN)).andReturn(), failedEvent);
        assertThat(jdbc.queryForList(query, UUID.class, PRINTER)).containsExactly(ticket);
        jdbc.update("update branch_printers set is_active=false where id=?", PRINTER);
        var later = body(false);
        assertAck(mvc.perform(request(later, TOKEN)).andReturn(),
                UUID.fromString(later.path("eventId").asText()));
        assertThat(jdbc.queryForList(query, UUID.class, PRINTER)).containsExactly(ticket);
    }

    @Autowired EntityManager entities;
    @Autowired DataSource dataSource;
    @Autowired JdbcTemplate jdbc;
    @Autowired PlatformTransactionManager transactionManager;
    @Autowired KitchenTicketReceiveService receiveService;
    @Autowired
    KitchenTicketUpdateService updateService;
    @MockitoSpyBean KitchenTicketMapper mapper;
    @MockitoSpyBean
    KitchenInboxRepository inboxRepository;
    @MockitoBean KitchenEventPublisher publisher;
    @MockitoBean KdsStationHealthService health;
    @MockitoBean CatalogIntegrationClient catalog;
    @MockitoBean OrderIntegrationClient order;

    private MockMvc mvc;
    private UUID area;
    private final List<KitchenRealtimeEvent> events = new CopyOnWriteArrayList<>();
    private final List<Boolean> sameConnections = new CopyOnWriteArrayList<>();
    private CountDownLatch commitEntered, releaseCommit;
    private volatile boolean pauseCommit, abortCommit;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry properties) {
        properties.add(
                "spring.datasource.url",
                () ->
                        "jdbc:h2:mem:ar15_"
                                + DIRECTORY.getFileName()
                                + ";DB_CLOSE_DELAY=0;DB_CLOSE_ON_EXIT=FALSE;MODE=PostgreSQL");
        properties.add("security.internal.secret-key", () -> "ar15-gateway-test-only");
        properties.add("kitchen.order-secret", () -> LEGACY);
        properties.add("bf.service-trust.grants-file", GRANTS::toString);
        properties.add("bf.service-trust.environment", () -> "ar15-test");
    }

    @BeforeEach
    void prepareOwnedFixture() throws Exception {
        writeRegistry();
        // H2 verifies the transaction boundary. The PostgreSQL provider suite exercises the real lock.
        doReturn(1).when(inboxRepository).acquireReceiptLock(anyLong());
        pauseCommit = false;
        abortCommit = false;
        commitEntered = new CountDownLatch(1);
        releaseCommit = new CountDownLatch(1);
        events.clear();
        sameConnections.clear();
        mvc =
                MockMvcBuilders.webAppContextSetup(context)
                        .addFilters(
                                context.getBean(TenantContextFilter.class),
                                context.getBean(InternalAuthFilter.class))
                        .apply(springSecurity())
                        .build();
        TenantContextHolder.setTenantId(TENANT);
        TenantContextHolder.setBranchId(BRANCH);
        new TransactionTemplate(transactionManager)
                .executeWithoutResult(
                        transaction -> {
                            var station =
                                    PrepArea.builder()
                                            .tenantId(TENANT)
                                            .branchId(BRANCH)
                                            .areaCode(
                                                    UUID.randomUUID()
                                                            .toString()
                                                            .replace("-", "")
                                                            .substring(0, 20))
                                            .areaName("AR15 owned station")
                                            .build();
                            entities.persist(station);
                            entities.flush();
                            area = station.getId();
                        });
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
        when(health.isStationOnline(any(), any(), any())).thenReturn(true);
        doAnswer(
                        call -> {
                            KitchenTicket ticket = call.getArgument(0);
                            assertThat(
                                            TransactionSynchronizationManager
                                                    .isActualTransactionActive())
                                    .isTrue();
                            Connection bound = DataSourceUtils.getConnection(dataSource);
                            try {
                                Connection jpa =
                                        entities.unwrap(Session.class)
                                                .doReturningWork(connection -> connection);
                                sameConnections.add(jpa == bound);
                                assertThat(jpa).isSameAs(bound);
                                assertThat(bound.getAutoCommit()).isFalse();
                                assertThat(bound.getTransactionIsolation())
                                        .isEqualTo(Connection.TRANSACTION_READ_COMMITTED);
                                assertThat(freshCount("kitchen_tickets", ticket.getEventId()))
                                        .isZero();
                                assertThat(freshCount("kitchen_inbox", ticket.getEventId()))
                                        .isZero();
                                assertThat(events)
                                        .noneMatch(
                                                event ->
                                                        event.getTicketId().equals(ticket.getId()));
                            } finally {
                                DataSourceUtils.releaseConnection(bound, dataSource);
                            }
                            TransactionSynchronizationManager.registerSynchronization(
                                    new TransactionSynchronization() {
                                        @Override
                                        public void beforeCommit(boolean readOnly) {
                                            if (abortCommit) {
                                                throw new IllegalStateException(
                                                        "Owned before-commit fault");
                                            }
                                            if (pauseCommit) {
                                                commitEntered.countDown();
                                                try {
                                                    assertThat(
                                                                    releaseCommit.await(
                                                                            10, TimeUnit.SECONDS))
                                                            .isTrue();
                                                } catch (InterruptedException interrupted) {
                                                    Thread.currentThread().interrupt();
                                                    throw new IllegalStateException(interrupted);
                                                }
                                            }
                                        }
                                    });
                            return call.callRealMethod();
                        })
                .when(mapper)
                .toResponse(any(KitchenTicket.class));
        doAnswer(
                        call -> {
                            KitchenRealtimeEvent event = call.getArgument(0);
                            if (event.getPrintJobId() != null) {
                                if (failPrinting) {
                                    throw new IllegalStateException("simulated print failure");
                                }
                                return null;
                            }
                            UUID id =
                                    jdbc.queryForObject(
                                            "select event_id from kitchen_tickets where id=?",
                                            UUID.class,
                                            event.getTicketId());
                            assertThat(freshCount("kitchen_tickets", id)).isEqualTo(1);
                            assertThat(freshCount("kitchen_inbox", id)).isEqualTo(1);
                            assertThat(event.getTicket()).isNotNull();
                            events.add(event);
                            return null;
                        })
                .when(publisher)
                .publishEvent(any());
    }

    @AfterEach
    void releaseOwnedRequest() {
        releaseCommit.countDown();
        SecurityContextHolder.clearContext();
        TenantContextHolder.clear();
        verifyNoInteractions(catalog, order);
    }

    @Test
    void proxyOwnsSinglePhysicalCommitBeforeAckAndPublication() throws Exception {
        assertThat(AopUtils.isAopProxy(receiveService)).isTrue();
        assertThat(AopUtils.isAopProxy(updateService)).isTrue();
        assertThat(
                        KitchenTicketReceiveService.class
                                .getMethod(
                                        "receive", KitchenTicketReceiveService.ReceiveCommand.class)
                                .getAnnotation(Transactional.class)
                                .propagation())
                .isEqualTo(Propagation.REQUIRED);
        Arrays.stream(InternalKitchenReceiverController.class.getDeclaredMethods())
                .filter(method -> method.isAnnotationPresent(PostMapping.class))
                .forEach(method -> assertThat(method.getAnnotation(Transactional.class)).isNull());
        ObjectNode body = body(false);
        UUID id = UUID.fromString(body.path("eventId").asText());
        pauseCommit = true;
        try (var worker = Executors.newSingleThreadExecutor()) {
            var response = worker.submit(() -> mvc.perform(request(body, TOKEN)).andReturn());
            try {
                assertThat(commitEntered.await(10, TimeUnit.SECONDS)).isTrue();
                assertThat(response.isDone()).isFalse();
                assertThat(events).isEmpty();
                assertThat(freshCount("kitchen_tickets", id)).isZero();
                assertThat(freshCount("kitchen_inbox", id)).isZero();
            } finally {
                releaseCommit.countDown();
            }
            assertAck(response.get(15, TimeUnit.SECONDS), id);
        }
        assertThat(sameConnections).containsExactly(true);
        assertThat(events)
                .extracting(KitchenRealtimeEvent::getEventType)
                .containsExactly("NEW_TICKET");
        assertThat(freshCount("kitchen_tickets", id)).isEqualTo(1);
        assertThat(freshCount("kitchen_inbox", id)).isEqualTo(1);
    }

    @Test
    void beforeCommitFailureRollsBackBothRowsAndSuppressesRegisteredPublication() throws Exception {
        ObjectNode body = body(false);
        UUID id = UUID.fromString(body.path("eventId").asText());
        abortCommit = true;
        var response = mvc.perform(request(body, TOKEN)).andReturn();
        assertThat(response.getResponse().getStatus()).isGreaterThanOrEqualTo(400);
        assertThat(freshCount("kitchen_tickets", id)).isZero();
        assertThat(freshCount("kitchen_inbox", id)).isZero();
        assertThat(events).isEmpty();
        assertThat(sameConnections).containsExactly(true);
    }

    @Test
    void individualMovePreservesTicketAndIgnoresLateRevisions() throws Exception {
        var body = body(false);
        var order = UUID.fromString(body.path("orderId").asText());
        var table = UUID.fromString(body.path("tableId").asText());
        var line = UUID.fromString(body.path("items").get(0).path("orderItemId").asText());
        var other = UUID.randomUUID().toString();
        var extra = ((ObjectNode) body.path("items").get(0)).deepCopy().put("orderItemId", other);
        var part = ((ObjectNode) body.path("parts").get(0)).deepCopy()
                .put("orderItemId", other).put("partId", UUID.randomUUID().toString());
        body.withArray("items").add(extra);
        body.withArray("parts").add(part);
        var event = UUID.fromString(body.path("eventId").asText());
        assertAck(mvc.perform(request(body, TOKEN)).andReturn(), event);
        events.clear();
        doAnswer(invocation -> {
            events.add(invocation.getArgument(0));
            return null;
        }).when(publisher).publishEvent(any());
        var move = new MoveTableKitchenDto(
                UUID.randomUUID(), order, table, UUID.randomUUID(), "Table C", line, "Table A", 2L);
        updateService.moveTable(TENANT, BRANCH, move);
        updateService.moveTable(TENANT, BRANCH, move);
        var query = JSON.createObjectNode().put("orderItemId", line.toString()).toString();
        var read = mvc.perform(post("/internal/kitchen/item-progress")
                .header("X-Tenant-Id", TENANT)
                .header("X-Branch-Id", BRANCH)
                .header("X-Internal-Secret", LEGACY)
                .contentType("application/json").content(query)).andReturn().getResponse();
        assertThat(read.getStatus()).isEqualTo(200);
        var data = JSON.readTree(read.getContentAsByteArray()).path("data");
        assertThat(data.path("orderItemId").asText()).isEqualTo(line.toString());
        assertThat(data.path("parts").get(0).path("state").asText()).isEqualTo("QUEUED");
        var denied = mvc.perform(post("/internal/kitchen/item-progress")
                .header("X-Tenant-Id", TENANT)
                .header("X-Branch-Id", BRANCH)
                .contentType("application/json").content(query)).andReturn().getResponse();
        assertThat(denied.getStatus()).isIn(401, 403);
        var facts = updateService.preparation(TENANT, BRANCH, line);
        assertThat(facts.parts()).hasSize(1);
        assertThat(facts.parts().getFirst().partId().toString())
                .isEqualTo(body.path("parts").get(0).path("partId").asText());
        assertThat(facts.parts().getFirst().state()).isEqualTo("QUEUED");
        assertThat(updateService.preparation(TENANT, UUID.randomUUID(), line).parts()).isEmpty();
        assertThat(updateService.preparation(UUID.randomUUID(), BRANCH, line).parts()).isEmpty();
        // After an undo, the current status alone cannot prove no stock was already charged.
        jdbc.update("""
                insert into kitchen_status_history
                    (id,tenant_id,branch_id,ticket_item_id,from_status,to_status,actor_id,is_undo,created_at)
                select ?,tenant_id,branch_id,id,'IN_PROGRESS','DONE',?,false,current_timestamp
                from kitchen_ticket_items where tenant_id=? and branch_id=? and order_item_id=?
                """, UUID.randomUUID(), UUID.randomUUID(), TENANT, BRANCH, line);
        assertThat(updateService.preparation(TENANT, BRANCH, line).parts()).isEmpty();
        updateService.moveTable(TENANT, BRANCH, new MoveTableKitchenDto(
                UUID.randomUUID(), order, table, UUID.randomUUID(), "Table B", line, "Table A", 1L));
        assertThat(events).extracting(KitchenRealtimeEvent::getEventType).containsExactly("TABLE_MOVED");
        assertThat(jdbc.queryForObject("select table_name from kitchen_tickets where event_id=?",
                String.class, event)).isEqualTo("Nhiều bàn");
        assertThat(jdbc.queryForObject("select serving_table_name from kitchen_ticket_items where order_item_id=?",
                String.class, line)).isEqualTo("Table C");
        assertThat(jdbc.queryForObject("select serving_table_name from kitchen_ticket_items where order_item_id=?",
                String.class, UUID.fromString(other))).isEqualTo("Table A");
    }

    @Test
    void rolledBackTableMoveCanRetryAndPublishesOnlyOnce() throws Exception {
        ObjectNode body = body(false);
        UUID firstEventId = UUID.fromString(body.path("eventId").asText());
        UUID orderId = UUID.fromString(body.path("orderId").asText());
        assertAck(mvc.perform(request(body, TOKEN)).andReturn(), firstEventId);
        events.clear();
        doAnswer(invocation -> {
            events.add(invocation.getArgument(0));
            return null;
        }).when(publisher).publishEvent(any());

        UUID moveId = UUID.randomUUID();
        var move = new MoveTableKitchenDto(moveId, orderId, null, UUID.randomUUID(), "Table B");
        new TransactionTemplate(transactionManager).executeWithoutResult(transaction -> {
            updateService.moveTable(TENANT, BRANCH, move);
            assertThat(events).isEmpty();
            transaction.setRollbackOnly();
        });

        assertThat(freshCount("kitchen_inbox", moveId)).isZero();
        assertThat(jdbc.queryForObject("select table_name from kitchen_tickets where event_id = ?",
                String.class, firstEventId)).isEqualTo("Table A");
        assertThat(events).isEmpty();

        updateService.moveTable(TENANT, BRANCH, move);
        updateService.moveTable(TENANT, BRANCH, move);

        assertThat(freshCount("kitchen_inbox", moveId)).isOne();
        assertThat(jdbc.queryForObject("select table_name from kitchen_tickets where event_id = ?",
                String.class, firstEventId)).isEqualTo("Table B");
        assertThat(events).extracting(KitchenRealtimeEvent::getEventType).containsExactly("TABLE_MOVED");
    }

    @ParameterizedTest
    @ValueSource(strings = {"tableId", "tableName", "orderCode", "takeawayOrderCode"})
    void metadataConflictsAndExactReplayNeverCreateSecondReceiptOrEvent(String field)
            throws Exception {
        ObjectNode body = body(field.equals("takeawayOrderCode"));
        UUID id = UUID.fromString(body.path("eventId").asText());
        assertAck(mvc.perform(request(body, TOKEN)).andReturn(), id);
        String proof =
                jdbc.queryForObject(
                        "select payload_hash from kitchen_inbox where event_id=?",
                        String.class,
                        id);
        assertAck(mvc.perform(request(body, TOKEN)).andReturn(), id);
        ObjectNode changed = body.deepCopy();
        changed.put(
                field.equals("takeawayOrderCode") ? "orderCode" : field,
                field.equals("tableId") ? UUID.randomUUID().toString() : "Changed metadata");
        assertError(
                mvc.perform(request(changed, TOKEN)).andReturn(), 409, "EVENT_CONTENT_CONFLICT");
        assertThat(
                        jdbc.queryForObject(
                                "select payload_hash from kitchen_inbox where event_id=?",
                                String.class,
                                id))
                .isEqualTo(proof);
        assertThat(freshCount("kitchen_tickets", id)).isEqualTo(1);
        assertThat(freshCount("kitchen_inbox", id)).isEqualTo(1);
        assertThat(events).hasSize(1);
        assertThat(sameConnections).containsExactly(true);
    }

    @Test
    void admissionAndScopeAreCheckedBeforeReplayAndProtectedEffects() throws Exception {
        ObjectNode body = body(false);
        UUID id = UUID.fromString(body.path("eventId").asText());
        assertError(
                mvc.perform(request(body, "A".repeat(43))).andReturn(),
                401,
                "SERVICE_AUTH_REQUIRED");
        assertError(
                mvc.perform(request(body, OTHER_PURPOSE)).andReturn(), 403, "PURPOSE_FORBIDDEN");
        // The real outer Common filter rejects forged actor headers before the service chain, using
        // its existing envelope.
        var forgedActor =
                mvc.perform(request(body, TOKEN).header("X-User-Role", "OWNER")).andReturn();
        assertThat(forgedActor.getResponse().getStatus()).isEqualTo(401);
        assertThat(
                        JSON.readTree(forgedActor.getResponse().getContentAsString())
                                .path("message")
                                .asText())
                .isEqualTo("Unauthorized: Invalid or missing internal gateway secret");
        assertThat(
                        JSON.readTree(forgedActor.getResponse().getContentAsString())
                                .path("success")
                                .asBoolean())
                .isFalse();
        assertThat(freshCount("kitchen_tickets", id)).isZero();
        assertThat(freshCount("kitchen_inbox", id)).isZero();
        assertThat(events).isEmpty();
        assertThat(sameConnections).isEmpty();
        assertAck(mvc.perform(request(body, TOKEN)).andReturn(), id);
        var wrongScope = request(body, TOKEN);
        wrongScope.header("X-Branch-Id", UUID.randomUUID());
        assertError(mvc.perform(wrongScope).andReturn(), 401, "SERVICE_AUTH_REQUIRED");
        assertError(
                mvc.perform(request(body, TOKEN, UUID.randomUUID())).andReturn(),
                403,
                "SERVICE_SCOPE_FORBIDDEN");
        assertThat(events).hasSize(1);
        assertThat(sameConnections).containsExactly(true);
    }

    @Test
    void dedicatedLegacyReceiveCompatibilityAndOfflineFallbackRemainAfterCommit() throws Exception {
        when(health.isStationOnline(any(), any(), any())).thenReturn(false);
        for (boolean takeaway : List.of(false, true)) {
            ObjectNode body = body(takeaway);
            UUID id = UUID.fromString(body.path("eventId").asText());
            var request = request(body, null).header("X-Internal-Secret", LEGACY);
            assertAck(mvc.perform(request).andReturn(), id);
            assertThat(freshCount("kitchen_tickets", id)).isEqualTo(1);
            assertThat(freshCount("kitchen_inbox", id)).isEqualTo(1);
        }
        assertThat(events)
                .extracting(KitchenRealtimeEvent::getEventType)
                .containsExactly(
                        "NEW_TICKET",
                        "KDS_FALLBACK_PRINT_REQUIRED",
                        "NEW_TICKET",
                        "KDS_FALLBACK_PRINT_REQUIRED");
    }

    @Test
    void cancellationRejectsStalePreparationAndBindsTheDurableReceipt() throws Exception {
        var batch = body(false);
        var part = batch.path("parts").get(0);
        var partId = part.path("partId").asText();
        UUID event = UUID.randomUUID();
        var cancel = JSON.createObjectNode()
                .put("eventId", event.toString())
                .put("orderId", batch.path("orderId").asText())
                .put("orderItemId", part.path("orderItemId").asText())
                .put("reason", "INPUT_ERROR");
        cancel.putArray("expectedPartIds").add(partId);
        var states = cancel.putObject("expectedPartStates").put(partId, "QUEUED");
        assertAck(mvc.perform(request(batch, TOKEN)).andReturn(), UUID.fromString(batch.path("eventId").asText()));
        events.clear();
        var endpoint = post("/internal/kitchen/cancel-item")
                .header("X-Tenant-Id", TENANT).header("X-Branch-Id", BRANCH)
                .header("X-Internal-Secret", LEGACY).contentType("application/json");
        var started = new CountDownLatch(1);
        doAnswer(call -> {
            started.countDown();
            return 1;
        }).when(inboxRepository).acquireReceiptLock(anyLong());
        try (var worker = Executors.newSingleThreadExecutor();
                var connection = dataSource.getConnection();
                var done = connection.prepareStatement("update kitchen_ticket_items set status='DONE' where part_id=?")) {
            connection.setAutoCommit(false);
            done.setObject(1, UUID.fromString(partId));
            assertThat(done.executeUpdate()).isOne();
            var cancelResult = worker.submit(() -> mvc.perform(endpoint.content(cancel.toString())).andReturn());
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            assertThat(cancelResult.isDone()).isFalse();
            connection.commit();
            assertThat(cancelResult.get(5, TimeUnit.SECONDS).getResponse().getStatus()).isEqualTo(400);
        }
        assertThat(freshCount("kitchen_inbox", event)).isZero();
        assertThat(events).isEmpty();
        states.put(partId, "DONE");
        doAnswer(call -> {
            KitchenRealtimeEvent notification = call.getArgument(0);
            assertThat(freshCount("kitchen_inbox", event)).isOne();
            events.add(notification);
            return null;
        }).when(publisher).publishEvent(any());
        var applied = mvc.perform(endpoint.content(cancel.toString())).andReturn();
        assertThat(applied.getResolvedException()).isNull();
        assertAck(applied, event);
        assertAck(mvc.perform(endpoint.content(cancel.toString())).andReturn(), event);
        states.put(partId, "QUEUED");
        assertThat(mvc.perform(endpoint.content(cancel.toString())).andReturn().getResponse().getStatus())
                .isEqualTo(400);
        assertThat(freshCount("kitchen_inbox", event)).isOne();
        assertThat(events).hasSize(1);
    }

    @Test
    void cancellationWaitsForAllExpectedPartsAndAcknowledgesTheReplayOnce() throws Exception {
        var first = body(false);
        var second = body(false);
        second.put("orderId", first.path("orderId").asText());
        String line = first.path("items").get(0).path("orderItemId").asText();
        ((ObjectNode) second.path("items").get(0)).put("orderItemId", line);
        ((ObjectNode) second.path("parts").get(0)).put("orderItemId", line);
        UUID cancellationId = UUID.randomUUID();
        var cancel = JSON.createObjectNode()
                .put("eventId", cancellationId.toString())
                .put("orderId", first.path("orderId").asText())
                .put("orderItemId", line)
                .put("reason", "INPUT_ERROR");
        cancel.putArray("expectedPartIds")
                .add(first.path("parts").get(0).path("partId").asText())
                .add(second.path("parts").get(0).path("partId").asText());
        var cancelRequest = post("/internal/kitchen/cancel-item")
                .header("X-Tenant-Id", TENANT)
                .header("X-Branch-Id", BRANCH)
                .header("X-Internal-Secret", LEGACY)
                .contentType("application/json")
                .content(cancel.toString());

        assertAck(mvc.perform(request(first, TOKEN)).andReturn(),
                UUID.fromString(first.path("eventId").asText()));
        events.clear();
        assertThat(mvc.perform(cancelRequest).andReturn().getResponse().getStatus()).isEqualTo(400);
        assertThat(freshCount("kitchen_inbox", cancellationId)).isZero();
        assertThat(events).isEmpty();

        assertAck(mvc.perform(request(second, TOKEN)).andReturn(),
                UUID.fromString(second.path("eventId").asText()));
        events.clear();
        doAnswer(call -> {
            KitchenRealtimeEvent event = call.getArgument(0);
            assertThat(freshCount("kitchen_inbox", cancellationId)).isOne();
            events.add(event);
            return null;
        }).when(publisher).publishEvent(any());
        var applied = mvc.perform(cancelRequest).andReturn();
        assertThat(applied.getResolvedException()).isNull();
        assertAck(applied, cancellationId);
        assertAck(mvc.perform(cancelRequest).andReturn(), cancellationId);
        assertThat(freshCount("kitchen_inbox", cancellationId)).isOne();
        assertThat(events).extracting(KitchenRealtimeEvent::getEventType)
                .containsExactly("ITEM_CANCELLED", "ITEM_CANCELLED");
    }

    private ObjectNode body(boolean takeaway) {
        UUID event = UUID.randomUUID(), ticket = UUID.randomUUID(), line = UUID.randomUUID();
        ObjectNode body =
                JSON.createObjectNode()
                        .put("eventId", event.toString())
                        .put("orderId", UUID.randomUUID().toString())
                        .put("batchId", UUID.randomUUID().toString())
                        .put("ticketId", ticket.toString())
                        .put("prepAreaId", area.toString())
                        .put("committedAt", "2026-12-04T00:00:00Z")
                        .put("orderCode", "AR15-ORDER");
        body.set(
                "parts",
                JSON.valueToTree(
                        List.of(
                                Map.of(
                                        "partId",
                                        UUID.randomUUID(),
                                        "orderItemId",
                                        line,
                                        "ticketId",
                                        ticket,
                                        "quantity",
                                        1,
                                        "prepAreaId",
                                        area,
                                        "references",
                                        Map.of("version", 1)))));
        body.set(
                "items",
                JSON.valueToTree(
                        List.of(
                                Map.of(
                                        "orderItemId",
                                        line,
                                        "quantity",
                                        1,
                                        "note",
                                        "note",
                                        "quote",
                                        Map.of(
                                                "variantId",
                                                UUID.randomUUID(),
                                                "productName",
                                                "Soup",
                                                "prepAreaId",
                                                area)))));
        if (takeaway) {
            body.put("schemaVersion", 2)
                    .put("orderType", "TAKEAWAY")
                    .put("queueNo", "001")
                    .put("businessDate", "2026-12-04");
        } else {
            body.put("tableId", UUID.randomUUID().toString()).put("tableName", "Table A");
        }
        return body;
    }

    private MockHttpServletRequestBuilder request(ObjectNode body, String token) throws Exception {
        return request(body, token, BRANCH);
    }

    private MockHttpServletRequestBuilder request(ObjectNode body, String token, UUID branch)
            throws Exception {
        String path = "/internal/kitchen/receive" + (body.has("schemaVersion") ? "-takeaway" : "");
        var request =
                post(path)
                        .secure(true)
                        .header("X-Tenant-Id", TENANT)
                        .header("X-Branch-Id", branch)
                        .contentType("application/json")
                        .content(JSON.writeValueAsBytes(body));
        if (token != null) {
            request.header("Authorization", "Bearer " + token);
        }
        return request;
    }

    private int freshCount(String table, UUID event) throws Exception {
        assertThat(List.of("kitchen_tickets", "kitchen_inbox")).contains(table);
        try (Connection connection = dataSource.getConnection();
                var statement =
                        connection.prepareStatement(
                                "select count(*) from " + table + " where event_id=?")) {
            statement.setObject(1, event);
            try (var result = statement.executeQuery()) {
                assertThat(result.next()).isTrue();
                return result.getInt(1);
            }
        }
    }

    private void assertAck(MvcResult result, UUID event) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(200);
        var data = JSON.readTree(result.getResponse().getContentAsString()).path("data");
        assertThat(data.path("eventId").asText()).isEqualTo(event.toString());
        assertThat(data.path("durable").asBoolean()).isTrue();
    }

    private void assertError(MvcResult result, int status, String code) throws Exception {
        assertThat(result.getResponse().getStatus())
                .as(result.getResponse().getContentAsString())
                .isEqualTo(status);
        assertThat(
                        JSON.readTree(result.getResponse().getContentAsString())
                                .path("errors")
                                .path("errorCode")
                                .asText())
                .isEqualTo(code);
    }

    private static String token() {
        byte[] value = new byte[32];
        new SecureRandom().nextBytes(value);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }

    private static Path directory() {
        try {
            return Files.createTempDirectory("ar15-receive-");
        } catch (Exception failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static void writeRegistry() throws Exception {
        List<Map<String, Object>> grants = new ArrayList<>();
        for (String token : List.of(TOKEN, OTHER_PURPOSE)) {
            var grant = new LinkedHashMap<String, Object>();
            grant.put("credentialId", token.equals(TOKEN) ? "receive" : "other-purpose");
            grant.put("serviceId", "order-service");
            grant.put("audience", "kitchen-service");
            grant.put("environment", "ar15-test");
            grant.put(
                    "verifier",
                    HexFormat.of()
                            .formatHex(
                                    MessageDigest.getInstance("SHA-256")
                                            .digest(token.getBytes(StandardCharsets.US_ASCII))));
            grant.put("enabled", true);
            grant.put("notBefore", Instant.now().minusSeconds(5).toString());
            grant.put("expiresAt", Instant.now().plusSeconds(3600).toString());
            grant.put(
                    "actions",
                    token.equals(TOKEN)
                            ? List.of(
                                    "KITCHEN_TICKET_RECEIVE_DINE_IN",
                                    "KITCHEN_TICKET_RECEIVE_TAKEAWAY")
                            : List.of("KITCHEN_ROUTE_RESOLVE"));
            grant.put("allowedScopes", List.of(Map.of("tenantId", TENANT, "branchId", BRANCH)));
            grant.put("grantRevision", "owned-fixture");
            grants.add(grant);
        }
        Files.writeString(
                GRANTS,
                JSON.writeValueAsString(
                        Map.of(
                                "schemaVersion",
                                1,
                                "validUntil",
                                Instant.now().plusSeconds(240).toString(),
                                "grants",
                                grants)));
    }

    @AfterAll
    static void removeOwnedRegistry() throws Exception {
        Files.deleteIfExists(GRANTS);
        Files.deleteIfExists(DIRECTORY);
    }
}
