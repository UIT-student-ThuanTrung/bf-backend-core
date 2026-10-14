package com.bf.auth.multitenancy;

import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Unit Test: TenantContextHolder Lifecycle & Scoped Execution")
class TenantContextTest {

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("TC-01: setTenantId và getTenantId lưu và đọc đúng giá trị trong thread hiện tại")
    void setAndGetTenantId_Success() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        assertThat(TenantContextHolder.getTenantId()).isEqualTo(tenantId);
        assertThat(TenantContextHolder.hasTenantId()).isTrue();
    }

    @Test
    @DisplayName("TC-02: requireTenantId ném IllegalStateException khi thiếu tenant context (Fail-closed)")
    void requireTenantId_WhenNull_ThrowsException() {
        TenantContextHolder.clear();

        assertThatThrownBy(TenantContextHolder::requireTenantId)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("Tenant context is missing for tenant-scoped operation");
    }

    @Test
    @DisplayName("TC-03: clear giải phóng toàn bộ TenantContextHolder và SystemScope")
    void clear_RemovesAllValues() {
        TenantContextHolder.setTenantId(UUID.randomUUID());
        TenantContextHolder.setSystemScope(true);

        TenantContextHolder.clear();

        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.hasTenantId()).isFalse();
        assertThat(TenantContextHolder.isSystemScope()).isFalse();
    }

    @Test
    @DisplayName("TC-04: executeAsSystem bật cờ system scope và tự khôi phục trạng thái cũ trong khối finally")
    void executeAsSystem_RestoresPreviousState() {
        TenantContextHolder.setSystemScope(false);

        String result = TenantContextHolder.executeAsSystem(() -> {
            assertThat(TenantContextHolder.isSystemScope()).isTrue();
            return "SUCCESS";
        });

        assertThat(result).isEqualTo("SUCCESS");
        assertThat(TenantContextHolder.isSystemScope()).isFalse();
    }

    @Test
    @DisplayName("TC-05: executeForTenant chuyển đổi tenant tạm thời và tự khôi phục tenant cũ trong finally")
    void executeForTenant_RestoresPreviousTenant() {
        UUID originalTenant = UUID.randomUUID();
        UUID tempTenant = UUID.randomUUID();

        TenantContextHolder.setTenantId(originalTenant);

        String result = TenantContextHolder.executeForTenant(tempTenant, () -> {
            assertThat(TenantContextHolder.getTenantId()).isEqualTo(tempTenant);
            return "TEMP_DONE";
        });

        assertThat(result).isEqualTo("TEMP_DONE");
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(originalTenant);
    }
}

