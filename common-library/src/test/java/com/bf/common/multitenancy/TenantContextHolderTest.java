package com.bf.common.multitenancy;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;

@DisplayName("TenantContextHolder — Unit Tests")
class TenantContextHolderTest {

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    // ─── getTenantId / setTenantId ────────────────────────────────────────────

    @Test
    @DisplayName("UT-01: setTenantId → getTenantId trả về đúng giá trị")
    void setAndGet_ShouldReturnSameTenantId() {
        UUID id = UUID.randomUUID();
        TenantContextHolder.setTenantId(id);
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(id);
    }

    @Test
    @DisplayName("UT-02: getTenantId trả về null khi chưa set")
    void getTenantId_WhenNotSet_ShouldReturnNull() {
        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    @Test
    @DisplayName("UT-03: hasTenantId trả về false khi chưa set")
    void hasTenantId_WhenNotSet_ShouldReturnFalse() {
        assertThat(TenantContextHolder.hasTenantId()).isFalse();
    }

    @Test
    @DisplayName("UT-04: hasTenantId trả về true sau khi set")
    void hasTenantId_WhenSet_ShouldReturnTrue() {
        TenantContextHolder.setTenantId(UUID.randomUUID());
        assertThat(TenantContextHolder.hasTenantId()).isTrue();
    }

    // ─── requireTenantId ──────────────────────────────────────────────────────

    @Test
    @DisplayName("UT-05: requireTenantId ném IllegalStateException khi context trống")
    void requireTenantId_WhenNotSet_ShouldThrow() {
        assertThatIllegalStateException()
                .isThrownBy(TenantContextHolder::requireTenantId)
                .withMessageContaining("Tenant context is missing");
    }

    @Test
    @DisplayName("UT-06: requireTenantId trả về đúng UUID khi context có sẵn")
    void requireTenantId_WhenSet_ShouldReturnId() {
        UUID id = UUID.randomUUID();
        TenantContextHolder.setTenantId(id);
        assertThat(TenantContextHolder.requireTenantId()).isEqualTo(id);
    }

    // ─── System Scope ─────────────────────────────────────────────────────────

    @Test
    @DisplayName("UT-07: isSystemScope mặc định là false")
    void isSystemScope_Default_ShouldBeFalse() {
        assertThat(TenantContextHolder.isSystemScope()).isFalse();
    }

    @Test
    @DisplayName("UT-08: setSystemScope(true) → isSystemScope trả về true")
    void setSystemScope_True_ShouldReturnTrue() {
        TenantContextHolder.setSystemScope(true);
        assertThat(TenantContextHolder.isSystemScope()).isTrue();
    }

    // ─── clear ────────────────────────────────────────────────────────────────

    @Test
    @DisplayName("UT-09: clear() xoá cả tenantId lẫn systemScope")
    void clear_ShouldResetBothFields() {
        TenantContextHolder.setTenantId(UUID.randomUUID());
        TenantContextHolder.setSystemScope(true);

        TenantContextHolder.clear();

        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.isSystemScope()).isFalse();
    }

    // ─── executeAsSystem ──────────────────────────────────────────────────────

    @Test
    @DisplayName("UT-10: executeAsSystem kích hoạt systemScope trong action và khôi phục sau")
    void executeAsSystem_ShouldSetAndRestoreScope() {
        AtomicReference<Boolean> scopeDuringAction = new AtomicReference<>();

        // runAsSystem — Runnable variant, không cần return value
        TenantContextHolder.runAsSystem(() ->
                scopeDuringAction.set(TenantContextHolder.isSystemScope()));

        assertThat(scopeDuringAction.get()).isTrue();
        assertThat(TenantContextHolder.isSystemScope()).isFalse();
    }

    @Test
    @DisplayName("UT-11: executeAsSystem khôi phục scope ngay cả khi action ném exception")
    void executeAsSystem_WhenActionThrows_ShouldRestoreScope() {
        // executeAsSystem — Supplier variant, dùng khi cần return value hoặc ném exception
        assertThatRuntimeException()
                .isThrownBy(() -> TenantContextHolder.executeAsSystem(() -> {
                    throw new RuntimeException("boom");
                }));

        assertThat(TenantContextHolder.isSystemScope()).isFalse();
    }

    // ─── executeForTenant ─────────────────────────────────────────────────────

    @Test
    @DisplayName("UT-12: executeForTenant set đúng tenantId trong action và khôi phục sau")
    void executeForTenant_ShouldSetAndRestoreTenantId() {
        UUID originalId = UUID.randomUUID();
        UUID tempId = UUID.randomUUID();
        TenantContextHolder.setTenantId(originalId);

        AtomicReference<UUID> idDuringAction = new AtomicReference<>();
        // runForTenant — Runnable variant, không cần return value
        TenantContextHolder.runForTenant(tempId, () ->
                idDuringAction.set(TenantContextHolder.getTenantId()));

        assertThat(idDuringAction.get()).isEqualTo(tempId);
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(originalId);
    }

    @Test
    @DisplayName("UT-13: runForTenant xoá tenantId nếu trước đó context trống")
    void executeForTenant_WhenNoPrevTenant_ShouldClearAfter() {
        UUID tempId = UUID.randomUUID();

        TenantContextHolder.runForTenant(tempId, () -> {});

        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    // ─── Thread isolation ─────────────────────────────────────────────────────

    @Test
    @DisplayName("UT-14: TenantId là thread-local, không bị chia sẻ giữa các thread")
    void tenantId_ShouldBeIsolatedPerThread() throws InterruptedException {
        UUID mainThreadId = UUID.randomUUID();
        TenantContextHolder.setTenantId(mainThreadId);

        AtomicReference<UUID> otherThreadId = new AtomicReference<>();
        Thread other = new Thread(() -> otherThreadId.set(TenantContextHolder.getTenantId()));
        other.start();
        other.join();

        assertThat(otherThreadId.get()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(mainThreadId);
    }
}
