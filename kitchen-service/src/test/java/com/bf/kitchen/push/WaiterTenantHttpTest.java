package com.bf.kitchen.push;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.internal.dto.KitchenReceiveItemDto;
import com.bf.kitchen.internal.dto.KitchenReceiveRequest;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.KitchenTicketService;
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
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "security.internal.secret-key=test-kitchen-scope-only",
        "spring.datasource.url=jdbc:h2:mem:waitertenant;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
})
@ActiveProfiles("test")
@DirtiesContext
class WaiterTenantHttpTest {
    @LocalServerPort
    private int port;

    @Autowired
    private PrepAreaRepository areas;

    @Autowired
    private KitchenTicketService tickets;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private WaiterPush push;

    private final UUID branch = UUID.randomUUID();
    private final UUID actor = UUID.randomUUID();

    private HttpResponse<String> call(HttpClient http, UUID tenant, String path, String body) throws Exception {
        var req = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/kitchen/" + path))
                .timeout(Duration.ofSeconds(10)).header("X-Tenant-Id", tenant.toString())
                .header("X-Branch-Id", branch.toString()).header("X-User-Id", actor.toString())
                .header("X-User-Role", "WAITER").header("X-Internal-Secret", "test-kitchen-scope-only");
        if (body != null) {
            req.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
        }
        return http.send(req.build(), HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void orderLookupAndSubscriptionRequireMatchingTenant() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID other = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID table = UUID.randomUUID();
        UUID ticket = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(branch);
        try {
            var station = areas.saveAndFlush(PrepArea.builder().tenantId(tenant).branchId(branch)
                    .areaCode("A").areaName("area-A").build());
            tickets.receiveTicket(branch, KitchenReceiveRequest.builder().eventId(UUID.randomUUID()).ticketId(ticket)
                    .orderId(order).batchId(UUID.randomUUID()).prepAreaId(station.getId()).orderType("DINE_IN")
                    .tableId(table).items(List.of(KitchenReceiveItemDto.builder().orderItemId(UUID.randomUUID())
                            .productName("private-dish").variantId(UUID.randomUUID()).quantity(1).build())).build());
        } finally {
            TenantContextHolder.clear();
        }
        UUID item = jdbc.queryForObject("select id from kitchen_ticket_items where ticket_id=?", UUID.class, ticket);
        var endpoint = URI.create("https://example.invalid/qa");
        when(push.validate(endpoint.toString())).thenReturn(endpoint);
        var body = """
                {"endpoint":"%s","watches":[{"itemId":"%s","tableId":"%s"}]}
                """.formatted(endpoint, item, table);
        try (var http = HttpClient.newHttpClient()) {
            var path = "orders/" + order + "/tickets";
            assertThat(call(http, tenant, path, null).body()).contains("private-dish");
            var foreign = call(http, other, path, null);
            assertThat(foreign.statusCode()).isEqualTo(200);
            assertThat(foreign.body()).doesNotContain("private-dish", ticket.toString());
            for (UUID scope : List.of(tenant, other)) {
                var config = call(http, scope, "waiter-push", null);
                assertThat(config.statusCode()).isEqualTo(200);
                assertThat(config.body()).doesNotContain(endpoint.toString(), item.toString());
            }
            assertThat(call(http, other, "waiter-push", body).statusCode()).isEqualTo(404);
            verify(push, never()).replace(any(), any(), any(), any(), any());
            assertThat(call(http, tenant, "waiter-push", body).statusCode()).isEqualTo(200);
            verify(push).replace(endpoint, tenant, branch, actor, Map.of(item, table));
        }
    }
}
