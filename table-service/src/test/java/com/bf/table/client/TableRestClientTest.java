package com.bf.table.client;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.client.impl.TableRestClient;
import com.bf.table.internal.dto.InternalTableSyncRequest;
import com.bf.table.entity.enums.TableStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.*;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class TableRestClientTest {
    private final RestClient.Builder builder = RestClient.builder();
    private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
    private final TableRestClient client = new TableRestClient(builder, "http://table.test", "test-only-secret");
    private final UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), table = UUID.randomUUID();
    private final InternalTableSyncRequest request = new InternalTableSyncRequest(TableStatus.AVAILABLE, null, null, null, null);

    @AfterEach void clear() { TenantContextHolder.clear(); }

    @Test void forwardsTenantAndExplicitBranch() {
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(UUID.randomUUID());
        expectSync();
        client.syncTableStatus(table, branch, request);
        server.verify();
    }

    @Test void forwardsTenantAndContextBranch() {
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(branch);
        expectSync();
        client.syncTableStatus(table, request);
        server.verify();
    }

    @Test void doesNotSendRequestsWithMissingTenantOrBranch() {
        TenantContextHolder.setBranchId(branch);
        assertThat(client.syncTableStatus(table, request)).isEmpty();
        TenantContextHolder.clear();
        TenantContextHolder.setTenantId(tenant);
        assertThat(client.syncTableStatus(table, request)).isEmpty();
        server.verify();
    }

    private void expectSync() {
        server.expect(requestTo("http://table.test/internal/v1/tables/" + table + "/sync-status"))
                .andExpect(method(HttpMethod.PUT))
                .andExpect(header("X-Tenant-Id", tenant.toString()))
                .andExpect(header("X-Branch-Id", branch.toString()))
                .andExpect(header("X-Internal-Secret", "test-only-secret"))
                .andRespond(withSuccess());
    }
}
