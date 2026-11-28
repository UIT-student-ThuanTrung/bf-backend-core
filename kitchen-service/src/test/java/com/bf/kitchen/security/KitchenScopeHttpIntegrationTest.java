package com.bf.kitchen.security;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.client.CatalogIntegrationClient;
import com.bf.kitchen.client.OrderIntegrationClient;
import com.bf.kitchen.client.dto.BranchAvailabilityClientDto;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.PrepAreaProductMapping;
import com.bf.kitchen.entity.StaffPrepAreaAssignment;
import com.bf.kitchen.entity.enums.PrepTargetType;
import com.bf.kitchen.internal.dto.KitchenReceiveItemDto;
import com.bf.kitchen.internal.dto.KitchenReceiveRequest;
import com.bf.kitchen.repository.PrepAreaProductMappingRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import com.bf.kitchen.service.KitchenTicketService;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "security.internal.secret-key=test-kitchen-scope-only",
        "spring.datasource.url=jdbc:h2:mem:kitchenscope;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
})
@ActiveProfiles("test")
@DirtiesContext
class KitchenScopeHttpIntegrationTest {
    @LocalServerPort int port;
    @Autowired PrepAreaRepository areas;
    @Autowired StaffPrepAreaAssignmentRepository assignments;
    @Autowired KitchenTicketService tickets;
    @Autowired JdbcTemplate jdbc;
    @Autowired PrepAreaProductMappingRepository mappings;
    @MockitoBean CatalogIntegrationClient catalog;
    @MockitoBean OrderIntegrationClient order;
    @MockitoBean KitchenEventPublisher events;
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID user = UUID.randomUUID();
    private UUID stationA;
    private UUID stationB;
    private UUID ticketA;
    private UUID ticketB;

    @BeforeEach
    void fixture() {
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(branch);
        try {
            PrepArea a = areas.saveAndFlush(PrepArea.builder().tenantId(tenant).branchId(branch)
                    .areaCode("A").areaName("station-A").isDefault(true).build());
            PrepArea b = areas.saveAndFlush(PrepArea.builder().tenantId(tenant).branchId(branch)
                    .areaCode("B").areaName("station-B").build());
            stationA = a.getId(); stationB = b.getId();
            assignments.saveAndFlush(StaffPrepAreaAssignment.builder().tenantId(tenant).branchId(branch)
                    .userId(user).prepArea(a).build());
            ticketA = receive(stationA, "only-A");
            ticketB = receive(stationB, "foreign-station-B");
            clearInvocations(events, catalog, order);
        } finally { TenantContextHolder.clear(); }
    }

    private UUID receive(UUID station, String name) {
        UUID ticket = UUID.randomUUID();
        tickets.receiveTicket(branch, KitchenReceiveRequest.builder().eventId(UUID.randomUUID()).ticketId(ticket)
                .orderId(UUID.randomUUID()).batchId(UUID.randomUUID()).prepAreaId(station).orderType("DINE_IN")
                .items(List.of(KitchenReceiveItemDto.builder().orderItemId(UUID.randomUUID())
                        .productName(name).variantId(UUID.randomUUID()).quantity(1).build())).build());
        return ticket;
    }

    private HttpResponse<String> request(String method, String path, String role, UUID requestBranch) throws Exception {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpRequest.Builder req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/kitchen" + path))
                    .timeout(Duration.ofSeconds(10)).header("X-Tenant-Id", tenant.toString())
                    .header("X-Branch-Id", requestBranch.toString()).header("X-User-Id", user.toString())
                    .header("X-User-Role", role).header("X-Internal-Secret", "test-kitchen-scope-only");
            HttpRequest.BodyPublisher body = path.endsWith("out-of-stock")
                    ? HttpRequest.BodyPublishers.ofString("{\"reason\":\"OUT_OF_STOCK\",\"reasonDetail\":\"test\"}")
                    : HttpRequest.BodyPublishers.noBody();
            return http.send(req.header("Content-Type", "application/json").method(method, body).build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void unassignedKitchenCannotReadTicketFromAnotherStation() throws Exception {
        HttpResponse<String> response = request("GET", "/tickets/" + ticketB, "KITCHEN", branch);
        assertThat(response.statusCode()).as("Response: %s", response.body()).isEqualTo(403);
        assertThat(response.body()).doesNotContain("foreign-station-B");
    }

    @Test
    void collectionAndMetricsOnlyIncludeAssignedStation() throws Exception {
        HttpResponse<String> response = request("GET", "/tickets", "KITCHEN", branch);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.body()).contains("only-A").doesNotContain("foreign-station-B");
        assertThat(request("GET", "/metrics/summary", "KITCHEN", branch).body()).contains("\"totalQueuedTickets\":1");
        assertThat(request("GET", "/tickets?prepAreaId=" + stationB, "KITCHEN", branch).statusCode()).isEqualTo(403);
        assertThat(request("GET", "/tickets/" + ticketA, "KITCHEN", branch).statusCode()).isEqualTo(200);
        assertThat(request("GET", "/tickets/" + ticketB, "OWNER", branch).statusCode()).isEqualTo(200);
        assertThat(request("GET", "/tickets/" + ticketB, "MANAGER", branch).statusCode()).isEqualTo(200);
    }

    @Test
    void deniedStationMutationsPrintAndAvailabilityHaveNoEffects() throws Exception {
        UUID item = jdbc.queryForObject("select id from kitchen_ticket_items where ticket_id=?", UUID.class, ticketB);
        for (String path : new String[]{"/items/" + item + "/undo", "/items/" + item + "/serve", "/tickets/" + ticketB + "/serve"}) {
            assertThat(request("POST", path, "KITCHEN", branch).statusCode()).isEqualTo(403);
        }
        assertThat(request("PATCH", "/items/" + item + "/status", "KITCHEN", branch).statusCode()).isEqualTo(403);
        assertThat(request("GET", "/tickets/" + ticketB + "/print", "KITCHEN", branch).statusCode()).isEqualTo(403);
        assertThat(request("GET", "/prep-areas/" + stationB + "/dishes-status", "KITCHEN", branch).statusCode()).isEqualTo(403);
        UUID product = productMapping(stationB, PrepTargetType.PRODUCT);
        assertThat(request("POST", "/dishes/" + product + "/out-of-stock", "KITCHEN", branch).statusCode()).isEqualTo(403);
        assertThat(request("POST", "/dishes/" + product + "/resume", "KITCHEN", branch).statusCode()).isEqualTo(403);
        assertThat(jdbc.queryForObject("select status from kitchen_ticket_items where id=?", String.class, item)).isEqualTo("QUEUED");
        assertThat(jdbc.queryForObject("select count(*) from kitchen_status_history where ticket_item_id=?", Integer.class, item)).isZero();
        verifyNoInteractions(catalog, order, events);
    }

    private UUID productMapping(UUID station, PrepTargetType type) {
        UUID product = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenant); TenantContextHolder.setBranchId(branch);
        try {
            mappings.saveAndFlush(PrepAreaProductMapping.builder().tenantId(tenant).branchId(branch)
                    .prepArea(areas.findById(station).orElseThrow()).targetType(type).targetId(product).build());
        } finally { TenantContextHolder.clear(); }
        return product;
    }

    @Test
    void assignedSingleProductAllowsExistingAvailabilityAction() throws Exception {
        UUID product = productMapping(stationA, PrepTargetType.PRODUCT);
        when(catalog.updateBranchAvailability(eq(product), eq(branch), any())).thenReturn(Optional.of(
                new BranchAvailabilityClientDto(UUID.randomUUID(), tenant, branch, product, "P", "test product", false,
                        null, null, null, user, Instant.now())));
        when(order.checkDraftOrders(product, branch)).thenReturn(Optional.empty());
        assertThat(request("POST", "/dishes/" + product + "/out-of-stock", "KITCHEN", branch).statusCode()).isEqualTo(200);
    }

    @Test
    void missingAssignmentInactiveOrUnverifiableCategoryFailsClosed() throws Exception {
        jdbc.update("delete from staff_prep_area_assignments where tenant_id=? and branch_id=? and user_id=?", tenant, branch, user);
        assertThat(request("GET", "/tickets", "KITCHEN", branch).body()).doesNotContain("only-A", "foreign-station-B");
        assertThat(request("GET", "/tickets/" + ticketA, "KITCHEN", branch).statusCode()).isEqualTo(403);
        productMapping(stationA, PrepTargetType.CATEGORY);
        UUID product = UUID.randomUUID();
        for (String role : new String[]{"KITCHEN", "OWNER", "MANAGER"}) {
            assertThat(request("POST", "/dishes/" + product + "/resume", role, branch).statusCode()).isEqualTo(403);
        }
        jdbc.update("update prep_areas set is_active=false where id=?", stationA);
        assertThat(request("GET", "/tickets/" + ticketA, "KITCHEN", branch).statusCode()).isEqualTo(403);
        assertThat(request("GET", "/tickets/" + ticketA, "OWNER", branch).statusCode()).isEqualTo(200);
        verifyNoInteractions(catalog, order, events);
    }

    @Test
    void crossBranchDoesNotExposeTicketAndCashierCannotProgress() throws Exception {
        assertThat(request("GET", "/tickets/" + ticketA, "OWNER", UUID.randomUUID()).statusCode()).isEqualTo(404);
        UUID item = jdbc.queryForObject("select id from kitchen_ticket_items where ticket_id=?", UUID.class, ticketA);
        assertThat(request("PATCH", "/items/" + item + "/status", "CASHIER", branch).statusCode()).isEqualTo(403);
        assertThat(request("GET", "/tickets/" + ticketA, "WAITER", branch).statusCode()).isEqualTo(200);
        verifyNoInteractions(catalog, order, events);
    }

    @Test
    void sameBranchUuidInAnotherTenantDoesNotExposeTheirTicket() throws Exception {
        UUID otherTenant = UUID.randomUUID();
        UUID foreignTicket;
        TenantContextHolder.setTenantId(otherTenant); TenantContextHolder.setBranchId(branch);
        try {
            PrepArea area = areas.saveAndFlush(PrepArea.builder().tenantId(otherTenant).branchId(branch)
                    .areaCode("FOREIGN").areaName("foreign-tenant-area").build());
            foreignTicket = receive(area.getId(), "foreign-tenant-product");
        } finally { TenantContextHolder.clear(); }
        clearInvocations(events, catalog, order);
        HttpResponse<String> response = request("GET", "/tickets/" + foreignTicket, "OWNER", branch);
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).doesNotContain("foreign-tenant-product");
        assertThat(request("GET", "/tickets", "KITCHEN", branch).body()).doesNotContain("foreign-tenant-product");
        verifyNoInteractions(catalog, order, events);
    }

    @Test
    void assignedActorCanProgressPrintAndServeWithVerifiedAuditIdentity() throws Exception {
        UUID item = jdbc.queryForObject("select id from kitchen_ticket_items where ticket_id=?", UUID.class, ticketA);
        assertThat(request("PATCH", "/items/" + item + "/status", "KITCHEN", branch).statusCode()).isEqualTo(200);
        assertThat(request("PATCH", "/items/" + item + "/status", "KITCHEN", branch).statusCode()).isEqualTo(200);
        assertThat(request("GET", "/tickets/" + ticketA + "/print", "KITCHEN", branch).statusCode()).isEqualTo(200);
        assertThat(request("POST", "/items/" + item + "/serve", "KITCHEN", branch).statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("select status from kitchen_ticket_items where id=?", String.class, item)).isEqualTo("SERVED");
        assertThat(jdbc.queryForList("select actor_id from kitchen_status_history where ticket_item_id=?", UUID.class, item))
                .hasSize(3).containsOnly(user);
    }

    @Test
    void internalRoutingNeedsCredentialAndScopeWithoutImpersonatingStaff() throws Exception {
        String body = "{\"items\":[{\"orderItemId\":\"" + UUID.randomUUID() + "\",\"productId\":\""
                + UUID.randomUUID() + "\",\"productName\":\"internal-product\",\"quantity\":1}]}";
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            for (boolean valid : new boolean[]{false, true}) {
                HttpRequest req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/v1/kitchen/route-items"))
                        .timeout(Duration.ofSeconds(10)).header("X-Tenant-Id", tenant.toString())
                        .header("X-Branch-Id", branch.toString()).header("X-Internal-Secret", valid ? "test-kitchen-scope-only" : "invalid")
                        .header("Content-Type", "application/json").POST(HttpRequest.BodyPublishers.ofString(body)).build();
                HttpResponse<String> response = http.send(req, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).as("Response: %s", response.body()).isEqualTo(valid ? 200 : 401);
                if (valid) { assertThat(response.body()).contains(stationA.toString()); }
            }
            HttpRequest missingTenant = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/internal/v1/kitchen/route-items"))
                    .timeout(Duration.ofSeconds(10)).header("X-Branch-Id", branch.toString())
                    .header("X-Internal-Secret", "test-kitchen-scope-only").header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            assertThat(http.send(missingTenant, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(403);
        }
        verifyNoInteractions(catalog, order, events);
    }
}
