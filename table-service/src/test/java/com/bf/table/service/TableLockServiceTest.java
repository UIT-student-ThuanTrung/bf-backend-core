package com.bf.table.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SuppressWarnings({"rawtypes", "unchecked"})
class TableLockServiceTest {
    private StringRedisTemplate redis;
    private TableRealtimePublisher publisher;
    private TableLockService service;
    private final UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID(),table=UUID.randomUUID();
    private final String owner=UUID.randomUUID().toString(),foreign=UUID.randomUUID().toString();
    private List<String> keys;

    @BeforeEach void setup() {
        redis=mock(StringRedisTemplate.class);publisher=mock(TableRealtimePublisher.class);
        service=new TableLockService(redis,publisher);ReflectionTestUtils.setField(service,"ttlSeconds",60L);
        keys=List.of("table:lock:"+tenant+":"+branch+":"+table);
    }
    private void acquiredResult(List result) {
        when(redis.execute(any(RedisScript.class),eq(keys),eq(owner),eq("60000"))).thenReturn(result);
    }
    private void releasedResult(Long result) {
        when(redis.execute(any(RedisScript.class),eq(keys),eq(owner))).thenReturn(result);
    }

    @Test void newAcquisitionReturnsOwnerAndPublishes() {
        acquiredResult(List.of(1L,owner));
        var result=service.acquireLock(table,owner,tenant,branch);
        assertThat(result.locked()).isTrue();assertThat(result.lockedBy()).isEqualTo(owner);
        assertThat(result.expiresInSeconds()).isEqualTo(60);
        verify(publisher).broadcastTableLocked(tenant,branch,table,owner);
    }
    @Test void conflictPreservesActualHolderWithoutEvent() {
        acquiredResult(List.of(0L,foreign));
        var result=service.acquireLock(table,owner,tenant,branch);
        assertThat(result.locked()).isFalse();assertThat(result.lockedBy()).isEqualTo(foreign);
        verifyNoInteractions(publisher);
    }
    @Test void confirmedRenewDoesNotPublishAcquiredAgain() {
        acquiredResult(List.of(2L,owner));
        assertThat(service.acquireLock(table,owner,tenant,branch).locked()).isTrue();
        verifyNoInteractions(publisher);
    }
    @Test void confirmedDeletePublishesUnlock() {
        releasedResult(1L);service.releaseLock(table,owner,tenant,branch);
        verify(publisher).broadcastTableUnlocked(tenant,branch,table);
    }
    @Test void absentReleaseIsIdempotentWithoutEvent() {
        releasedResult(0L);service.releaseLock(table,owner,tenant,branch);verifyNoInteractions(publisher);
    }
    @Test void foreignReleaseIsForbiddenWithoutEvent() {
        releasedResult(-1L);
        assertThatThrownBy(()->service.releaseLock(table,owner,tenant,branch)).isInstanceOf(AccessDeniedException.class);
        verifyNoInteractions(publisher);
    }
    @Test void invalidOwnerAndScopeNeverAccessRedis() {
        for(String invalid:new String[]{null,""," ","old-device-label"}) {
            assertThatThrownBy(()->service.releaseLock(table,invalid,tenant,branch)).isInstanceOf(IllegalArgumentException.class);
            assertThatThrownBy(()->service.acquireLock(table,invalid,tenant,branch)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(()->service.acquireLock(table,owner,tenant,null)).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(redis,publisher);
    }
    @Test void missingOrMalformedAcquireAcknowledgmentIsUnknown() {
        for(List result:new List[]{null,List.of(),List.of(9L,owner),List.of(1L,foreign)}) {
            acquiredResult(result);
            assertThatThrownBy(()->service.acquireLock(table,owner,tenant,branch))
                    .isInstanceOf(TableLockService.LockStoreUnavailableException.class).hasMessageContaining("unknown");
        }
        verifyNoInteractions(publisher);
    }
    @Test void redisFailureNeverClaimsSuccessOrPublishes() {
        when(redis.execute(any(RedisScript.class),anyList(),any(),any())).thenThrow(new RedisConnectionFailureException("qa failure"));
        when(redis.execute(any(RedisScript.class),anyList(),any())).thenThrow(new RedisConnectionFailureException("qa failure"));
        assertThatThrownBy(()->service.acquireLock(table,owner,tenant,branch)).isInstanceOf(TableLockService.LockStoreUnavailableException.class);
        assertThatThrownBy(()->service.releaseLock(table,owner,tenant,branch)).isInstanceOf(TableLockService.LockStoreUnavailableException.class);
        verifyNoInteractions(publisher);
    }
    @Test void publicationFailureDoesNotChangeConfirmedRedisOutcome() {
        acquiredResult(List.of(1L,owner));releasedResult(1L);
        doThrow(new IllegalStateException("qa publication failure")).when(publisher).broadcastTableLocked(tenant,branch,table,owner);
        doThrow(new IllegalStateException("qa publication failure")).when(publisher).broadcastTableUnlocked(tenant,branch,table);
        assertThat(service.acquireLock(table,owner,tenant,branch).locked()).isTrue();
        assertThatCode(()->service.releaseLock(table,owner,tenant,branch)).doesNotThrowAnyException();
    }
    @Test void readProjectionRetainsCurrentScopeKey() {
        ValueOperations<String,String> values=mock(ValueOperations.class);when(redis.opsForValue()).thenReturn(values);
        when(values.get(keys.getFirst())).thenReturn(owner);
        assertThat(service.getLockHolder(table,tenant,branch)).contains(owner);
        assertThat(service.getLockHolder(table,tenant,null)).isEmpty();
    }
    @Test void missingReleaseAcknowledgmentIsUnknown() {
        releasedResult(null);
        assertThatThrownBy(()->service.releaseLock(table,owner,tenant,branch)).isInstanceOf(TableLockService.LockStoreUnavailableException.class);
        verifyNoInteractions(publisher);
    }
}
