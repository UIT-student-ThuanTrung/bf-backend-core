package com.bf.auth.multitenancy;

import com.bf.auth.entity.User;
import com.bf.common.multitenancy.TenantEntityListener;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Unit Test: TenantEntityListener PrePersist Hook")
class TenantEntityListenerTest {

    private final TenantEntityListener listener = new TenantEntityListener();

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("TC-01: Tự động gán tenantId từ TenantContext khi entity chưa có tenantId")
    void prePersist_PopulatesTenantIdFromContext() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        User user = new User();
        user.setUsername("staff1");

        listener.prePersist(user);

        assertThat(user.getTenantId()).isEqualTo(tenantId);
    }

    @Test
    @DisplayName("TC-02: Không ghi đè tenantId nếu entity đã được gán sẵn tenantId tường minh")
    void prePersist_DoesNotOverwriteExistingTenantId() {
        UUID existingTenantId = UUID.randomUUID();
        UUID contextTenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(contextTenantId);

        User user = new User();
        user.setTenantId(existingTenantId);

        listener.prePersist(user);

        assertThat(user.getTenantId()).isEqualTo(existingTenantId);
    }

    @Test
    @DisplayName("TC-03: Không làm gì nếu TenantContext không có tenantId")
    void prePersist_WhenNoTenantInContext_RemainsNull() {
        TenantContextHolder.clear();

        User user = new User();
        listener.prePersist(user);

        assertThat(user.getTenantId()).isNull();
    }
}

