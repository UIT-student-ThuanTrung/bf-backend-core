package com.bf.table.security;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.entity.Area;
import com.bf.table.entity.DiningTable;
import com.bf.table.repository.DiningTableRepository;
import com.bf.table.repository.AreaRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "security.internal.secret-key=test-branch-scope-only",
        "spring.datasource.url=jdbc:h2:mem:tenanttable;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
})
@ActiveProfiles("test")
@DirtiesContext
class TableTenantHttpTest {
    @LocalServerPort
    private int port;

    @Autowired
    private DiningTableRepository tables;

    private UUID tableId;
    private UUID areaId;

    @Autowired
    private AreaRepository areas;

    @MockitoBean
    private StringRedisTemplate redis;
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();

    @BeforeEach
    void fixture() {
        TenantContextHolder.setTenantId(tenant);
        try {
            var row = areas.saveAndFlush(Area.builder().tenantId(tenant).branchId(branch)
                    .areaCode("A").areaName("scoped-area").build());
            areaId = row.getId();
            tableId = tables.saveAndFlush(DiningTable.builder().tenantId(tenant).branchId(branch).area(row)
                    .tableCode("T").tableName("private-table").build()).getId();
        } finally {
            TenantContextHolder.clear();
        }
    }

    private final UUID actor = UUID.randomUUID();

    private HttpResponse<String> call(HttpClient http, UUID scope, String method, String path, String body)
            throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/api/v1/" + path))
                .timeout(Duration.ofSeconds(10))
                .header("X-Tenant-Id", scope.toString())
                .header("X-Branch-Id", branch.toString())
                .header("X-User-Id", actor.toString())
                .header("X-User-Role", "OWNER")
                .header("X-Internal-Secret", "test-branch-scope-only")
                .header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
        return http.send(request, HttpResponse.BodyHandlers.ofString());
    }

    @Test
    void sameBranchIdDoesNotGrantAccessToAnotherTenant() throws Exception {
        var other = UUID.randomUUID();
        try (var http = HttpClient.newHttpClient()) {
            var area = call(http, tenant, "GET", "areas", "");
            assertThat(area.statusCode()).isEqualTo(200);
            assertThat(area.body()).contains("scoped-area");
            var otherArea = call(http, other, "POST", "areas", """
                    {"areaName":"Other floor","areaCode":"B"}
                    """);
            assertThat(otherArea.statusCode()).isIn(200, 201);
            var foreign = call(http, other, "GET", "areas", "");
            assertThat(foreign.statusCode()).isEqualTo(200);
            assertThat(foreign.body()).contains("Other floor").doesNotContain("scoped-area");
            assertThat(call(http, tenant, "GET", "areas", "").body()).doesNotContain("Other floor");
            var create = """
                    {"tableCode":"T9","tableName":"Foreign attempt","areaId":"%s","capacity":4}
                    """.formatted(areaId);
            denied(call(http, other, "POST", "tables", create));
            var path = "tables/" + tableId;
            var overview = call(http, other, "GET", "tables/overview", "");
            assertThat(overview.statusCode()).isEqualTo(200);
            assertThat(overview.body()).doesNotContain(tableId.toString(), "private-table");
            denied(call(http, other, "GET", path, ""));
            denied(call(http, other, "PATCH", path + "/status", """
                    {"status":"RESERVED"}
                    """));
            denied(call(http, other, "POST", path + "/lock", """
                    {"lockedBy":"%s"}
                    """.formatted(actor)));
            denied(call(http, other, "DELETE", path + "/lock", ""));
            var original = call(http, tenant, "GET", path, "");
            assertThat(original.statusCode()).isEqualTo(200);
            assertThat(original.body()).contains("private-table", "AVAILABLE");
            assertThat(call(http, tenant, "GET", "tables/overview", "").body())
                    .contains("private-table").doesNotContain("Foreign attempt");
        }
    }

    private void denied(HttpResponse<String> response) {
        assertThat(response.statusCode()).as(response.request().uri().getPath()).isIn(403, 404);
        assertThat(response.body()).doesNotContain("private-table", "scoped-area");
    }
}
