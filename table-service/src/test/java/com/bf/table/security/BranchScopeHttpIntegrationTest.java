package com.bf.table.security;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.entity.Area;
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
        "spring.datasource.url=jdbc:h2:mem:branchscope;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
})
@ActiveProfiles("test")
@DirtiesContext
class BranchScopeHttpIntegrationTest {
    @LocalServerPort int port;
    @Autowired AreaRepository areas;
    @MockitoBean StringRedisTemplate redis;
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();

    @BeforeEach
    void fixture() {
        TenantContextHolder.setTenantId(tenant);
        try {
            areas.saveAndFlush(Area.builder().tenantId(tenant).branchId(branch)
                    .areaCode("A").areaName("scoped-area").build());
        } finally {
            TenantContextHolder.clear();
        }
    }

    private HttpResponse<String> get(String role, UUID verifiedBranch, boolean credential) throws Exception {
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port
                    + "/api/v1/areas?branchId=" + branch)).timeout(Duration.ofSeconds(10))
                    .header("X-Tenant-Id", tenant.toString()).header("X-User-Id", UUID.randomUUID().toString())
                    .header("X-User-Role", role);
            if (verifiedBranch != null) { request.header("X-Branch-Id", verifiedBranch.toString()); }
            if (credential) { request.header("X-Internal-Secret", "test-branch-scope-only"); }
            return http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void authenticatedBranchlessStaffCannotChooseBranchThroughQuery() throws Exception {
        HttpResponse<String> response = get("CASHIER", null, true);
        assertThat(response.statusCode()).as("Response: %s", response.body()).isEqualTo(403);
        assertThat(response.body()).doesNotContain("scoped-area");
    }

    @Test
    void verifiedMatchingBranchWorksForStaffAndOwner() throws Exception {
        for (String role : new String[]{"CASHIER", "OWNER", "MANAGER"}) {
            HttpResponse<String> response = get(role, branch, true);
            assertThat(response.statusCode()).isEqualTo(200);
            assertThat(response.body()).contains("scoped-area");
        }
    }

    @Test
    void roleAloneCannotAuthorizeAnotherBranchAndHeadersNeedCredential() throws Exception {
        for (String role : new String[]{"CASHIER", "OWNER", "MANAGER"}) {
            assertThat(get(role, UUID.randomUUID(), true).statusCode()).isEqualTo(403);
            assertThat(get(role, null, true).statusCode()).isEqualTo(403);
        }
        assertThat(get("CASHIER", branch, false).statusCode()).isEqualTo(401);
    }
}
