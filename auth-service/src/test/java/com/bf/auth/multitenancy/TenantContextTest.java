package com.bf.auth.multitenancy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Unit Test: TenantContext Lifecycle & Scoped Execution")
class TenantContextTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    @DisplayName("TC-01: setTenantId và getTenantId lưu và đọc đúng giá trị trong thread hiện tại")
    void setAndGetTenantId_Success() {
        UUID tenantId = UUID.randomUUID();
        TenantContext.setTenantId(tenantId);

        assertThat(TenantContext.getTenantId()).isEqualTo(tenantId);
        assertThat(TenantContext.hasTenantId()).isTrue();
    }

    @Test
    @DisplayName("TC-02: requireTenantId ném IllegalStateException khi thiếu tenant context (Fail-closed)")
    void requireTenantId_WhenNull_ThrowsException() {
        TenantContext.clear();

        assertThatThrownBy(TenantContext::requireTenantId)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Tenant context is missing for tenant-scoped operation");
    }

    @Test
    @DisplayName("TC-03: clear giải phóng toàn bộ TenantContext và SystemScope")
    void clear_RemovesAllValues() {
        TenantContext.setTenantId(UUID.randomUUID());
        TenantContext.setSystemScope(true);

        TenantContext.clear();

        assertThat(TenantContext.getTenantId()).isNull();
        assertThat(TenantContext.hasTenantId()).isFalse();
        assertThat(TenantContext.isSystemScope()).isFalse();
    }

    @Test
    @DisplayName("TC-04: executeAsSystem bật cờ system scope và tự khôi phục trạng thái cũ trong khối finally")
    void executeAsSystem_RestoresPreviousState() {
        TenantContext.setSystemScope(false);

        String result = TenantContext.executeAsSystem(() -> {
            assertThat(TenantContext.isSystemScope()).isTrue();
            return "SUCCESS";
        });

        assertThat(result).isEqualTo("SUCCESS");
        assertThat(TenantContext.isSystemScope()).isFalse();
    }

    @Test
    @DisplayName("TC-05: executeForTenant chuyển đổi tenant tạm thời và tự khôi phục tenant cũ trong finally")
    void executeForTenant_RestoresPreviousTenant() {
        UUID originalTenant = UUID.randomUUID();
        UUID tempTenant = UUID.randomUUID();

        TenantContext.setTenantId(originalTenant);

        String result = TenantContext.executeForTenant(tempTenant, () -> {
            assertThat(TenantContext.getTenantId()).isEqualTo(tempTenant);
            return "TEMP_DONE";
        });

        assertThat(result).isEqualTo("TEMP_DONE");
        assertThat(TenantContext.getTenantId()).isEqualTo(originalTenant);
    }
}

