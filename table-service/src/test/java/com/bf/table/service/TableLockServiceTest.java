package com.bf.table.service;

import com.bf.table.dto.response.TableLockResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TableLockServiceTest {

    @Mock
    private StringRedisTemplate stringRedisTemplate;

    @Mock
    private ValueOperations<String, String> valueOperations;

    @Mock
    private TableRealtimePublisher tableRealtimePublisher;

    @InjectMocks
    private TableLockService tableLockService;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID tableId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(tableLockService, "ttlSeconds", 60L);
        lenient().when(stringRedisTemplate.opsForValue()).thenReturn(valueOperations);
    }

    @Test
    @DisplayName("TC-06: Người thứ 1 acquire lock thành công khi bàn chưa ai giữ")
    void shouldAcquireLockSuccessfully_WhenTableNotLocked() {
        when(valueOperations.setIfAbsent(anyString(), eq("Thu Ngan 1"), any(Duration.class)))
                .thenReturn(Boolean.TRUE);

        TableLockResponse response = tableLockService.acquireLock(tableId, "Thu Ngan 1", tenantId, branchId);

        assertThat(response.locked()).isTrue();
        assertThat(response.lockedBy()).isEqualTo("Thu Ngan 1");
        assertThat(response.expiresInSeconds()).isEqualTo(60L);
        verify(tableRealtimePublisher, times(1)).broadcastTableLocked(tenantId, branchId, tableId, "Thu Ngan 1");
    }

    @Test
    @DisplayName("TC-06: Người thứ 2 cố acquire lock trên bàn đã có người giữ -> Thất bại, trả conflict")
    void shouldFailToAcquireLock_WhenTableAlreadyLockedByAnotherUser() {
        when(valueOperations.setIfAbsent(anyString(), eq("Thu Ngan 2"), any(Duration.class)))
                .thenReturn(Boolean.FALSE);
        when(valueOperations.get(anyString())).thenReturn("Thu Ngan 1");

        TableLockResponse response = tableLockService.acquireLock(tableId, "Thu Ngan 2", tenantId, branchId);

        assertThat(response.locked()).isFalse();
        assertThat(response.lockedBy()).isEqualTo("Thu Ngan 1");
        assertThat(response.message()).contains("Thu Ngan 1");
        verify(tableRealtimePublisher, never()).broadcastTableLocked(any(), any(), any(), eq("Thu Ngan 2"));
    }

    @Test
    @DisplayName("Gia hạn giữ bàn (Renew lock) khi cùng người dùng gửi yêu cầu")
    void shouldRenewLock_WhenSameUserReAcquiresLock() {
        when(valueOperations.setIfAbsent(anyString(), eq("Thu Ngan 1"), any(Duration.class)))
                .thenReturn(Boolean.FALSE);
        when(valueOperations.get(anyString())).thenReturn("Thu Ngan 1");

        TableLockResponse response = tableLockService.acquireLock(tableId, "Thu Ngan 1", tenantId, branchId);

        assertThat(response.locked()).isTrue();
        assertThat(response.lockedBy()).isEqualTo("Thu Ngan 1");
        verify(stringRedisTemplate, times(1)).expire(anyString(), any(Duration.class));
    }

    @Test
    @DisplayName("Giải phóng khóa thành công khi người đang giữ bàn yêu cầu unlock")
    void shouldReleaseLock_WhenOwnerRequestsUnlock() {
        when(valueOperations.get(anyString())).thenReturn("Thu Ngan 1");

        tableLockService.releaseLock(tableId, "Thu Ngan 1", tenantId, branchId);

        verify(stringRedisTemplate, times(1)).delete(anyString());
        verify(tableRealtimePublisher, times(1)).broadcastTableUnlocked(tenantId, branchId, tableId);
    }

    @Test
    @DisplayName("Tra cứu người giữ khóa trong Redis")
    void shouldGetLockHolderSuccessfully() {
        when(valueOperations.get(anyString())).thenReturn("Thu Ngan 1");

        Optional<String> holder = tableLockService.getLockHolder(tableId, tenantId, branchId);

        assertThat(holder).isPresent().contains("Thu Ngan 1");
    }

    @Test
    @DisplayName("Từ chối acquire lock khi thiếu branchId")
    void shouldRejectAcquireLock_WhenMissingBranchId() {
        TableLockResponse response = tableLockService.acquireLock(tableId, "Thu Ngan 1", tenantId, null);

        assertThat(response.locked()).isFalse();
        assertThat(response.message()).contains("Missing table lock identifier parameters");
    }
}
