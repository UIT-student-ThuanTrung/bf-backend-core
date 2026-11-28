package com.bf.table.service;

import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceClientConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

@Tag("redis-lock")
@SuppressWarnings({"rawtypes", "unchecked"})
class TableLockRedisIntegrationTest {
    private static LettuceConnectionFactory connections;
    private static StringRedisTemplate redis;
    private TableRealtimePublisher publisher;
    private TableLockService service;
    private final UUID tenant=UUID.randomUUID(),branch=UUID.randomUUID(),table=UUID.randomUUID();
    private final String owner=UUID.randomUUID().toString(),other=UUID.randomUUID().toString();
    private final Set<String> ownedKeys=new HashSet<>();
    private String key;

    @BeforeAll static void connect() {
        if(!"127.0.0.1".equals(System.getenv("TABLE_LOCK_TEST_REDIS_HOST"))
                || !System.getenv().getOrDefault("TABLE_LOCK_TEST_RUN_ID","").matches("[a-f0-9]{32}")) {
            throw new IllegalStateException("Owned Redis fixture required");
        }
        var config=new RedisStandaloneConfiguration("127.0.0.1",Integer.parseInt(System.getenv("TABLE_LOCK_TEST_REDIS_PORT")));
        config.setPassword(System.getenv("TABLE_LOCK_TEST_REDIS_PASSWORD"));
        connections=new LettuceConnectionFactory(config,LettuceClientConfiguration.builder()
                .commandTimeout(Duration.ofSeconds(3)).shutdownTimeout(Duration.ZERO).build());
        connections.afterPropertiesSet();connections.start();
        redis=new StringRedisTemplate(connections);redis.afterPropertiesSet();
    }
    @AfterAll static void disconnect() {if(connections!=null)connections.destroy();}
    @BeforeEach void setup() {
        publisher=mock(TableRealtimePublisher.class);service=createService(redis);
        key="table:lock:"+tenant+":"+branch+":"+table;ownedKeys.add(key);
    }
    private TableLockService createService(StringRedisTemplate store) {
        var lock=new TableLockService(store,publisher);ReflectionTestUtils.setField(lock,"ttlSeconds",60L);return lock;
    }
    @AfterEach void cleanup() {if(redis!=null)redis.delete(ownedKeys);}

    @Test void concurrentDifferentOwnersProduceOneWinnerAndOneAcquireEvent() throws Exception {
        var start=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()) {
            var futures=new ArrayList<Future<Boolean>>();
            for(int i=0;i<8;i++) {
                String actor=UUID.randomUUID().toString();
                futures.add(pool.submit(()->{if(!start.await(5,TimeUnit.SECONDS))throw new IllegalStateException("start timeout");
                    return service.acquireLock(table,actor,tenant,branch).locked();}));
            }
            start.countDown();int winners=0;
            for(var future:futures)if(future.get(10,TimeUnit.SECONDS))winners++;
            assertThat(winners).isEqualTo(1);
        }
        assertThat(redis.opsForValue().get(key)).isNotBlank();
        assertThat(redis.getExpire(key,TimeUnit.MILLISECONDS)).isBetween(1L,60000L);
        verify(publisher).broadcastTableLocked(any(),any(),any(),any());
    }
    @Test void ownerRenewsTtlWithoutAcquiredEventAndForeignOwnerCannotRenew() {
        redis.opsForValue().set(key,owner,Duration.ofSeconds(5));
        assertThat(service.acquireLock(table,owner,tenant,branch).locked()).isTrue();
        assertThat(redis.getExpire(key,TimeUnit.MILLISECONDS)).isGreaterThan(5000L).isLessThanOrEqualTo(60000L);
        long before=redis.getExpire(key,TimeUnit.MILLISECONDS);
        assertThat(service.acquireLock(table,other,tenant,branch).locked()).isFalse();
        assertThat(redis.getExpire(key,TimeUnit.MILLISECONDS)).isLessThanOrEqualTo(before);
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner);verifyNoInteractions(publisher);
    }
    @Test void lateFormerOwnerCannotDeleteOrRenewNewOwnersLockAfterExpiry() {
        service.acquireLock(table,owner,tenant,branch);
        // Actual Redis expiry at a past timestamp; no sleeps or production hooks.
        redis.expireAt(key,Instant.EPOCH);
        assertThat(redis.hasKey(key)).isFalse();
        assertThat(service.acquireLock(table,other,tenant,branch).locked()).isTrue();reset(publisher);
        assertThatThrownBy(()->service.releaseLock(table,owner,tenant,branch)).isInstanceOf(AccessDeniedException.class);
        assertThat(service.acquireLock(table,owner,tenant,branch).locked()).isFalse();
        assertThat(redis.opsForValue().get(key)).isEqualTo(other);verifyNoInteractions(publisher);
    }
    @Test void ownReleaseAndRepeatedAbsentReleaseOnlyPublishOnce() {
        redis.opsForValue().set(key,owner,Duration.ofSeconds(60));
        service.releaseLock(table,owner,tenant,branch);service.releaseLock(table,owner,tenant,branch);
        assertThat(redis.hasKey(key)).isFalse();verify(publisher).broadcastTableUnlocked(tenant,branch,table);
    }
    @Test void tenantAndBranchArePartOfTheActualRedisOwnershipKey() {
        service.acquireLock(table,owner,tenant,branch);
        UUID otherBranch=UUID.randomUUID(),otherTenant=UUID.randomUUID();
        ownedKeys.add("table:lock:"+tenant+":"+otherBranch+":"+table);
        ownedKeys.add("table:lock:"+otherTenant+":"+branch+":"+table);
        assertThat(service.acquireLock(table,other,tenant,otherBranch).locked()).isTrue();
        assertThat(service.acquireLock(table,other,otherTenant,branch).locked()).isTrue();
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner);
        verify(publisher,times(3)).broadcastTableLocked(any(),any(),any(),any());
    }
    @Test void publisherFailureCannotTurnConfirmedRedisTransitionIntoOfflineFallback() {
        doThrow(new IllegalStateException("qa publication failure")).when(publisher).broadcastTableLocked(any(),any(),any(),any());
        doThrow(new IllegalStateException("qa publication failure")).when(publisher).broadcastTableUnlocked(any(),any(),any());
        var result=service.acquireLock(table,owner,tenant,branch);
        assertThat(result.locked()).isTrue();assertThat(result.message()).doesNotContain("Fallback");
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner);
        service.releaseLock(table,owner,tenant,branch);assertThat(redis.hasKey(key)).isFalse();
    }
    @Test void lostAcquireReplyCanBeUnknownEvenThoughRealRedisCommitted() {
        var transport=spy(redis);
        doAnswer(call->{call.callRealMethod();throw new RedisConnectionFailureException("qa lost reply after Redis commit");})
                .when(transport).execute(any(RedisScript.class),anyList(),any(),any());
        var uncertain=createService(transport);
        assertThatThrownBy(()->uncertain.acquireLock(table,owner,tenant,branch))
                .isInstanceOf(TableLockService.LockStoreUnavailableException.class).hasMessageContaining("unknown");
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner);verifyNoInteractions(publisher);
        assertThat(service.acquireLock(table,owner,tenant,branch).locked()).isTrue();verifyNoInteractions(publisher);
    }
    @Test void lostReleaseReplyCanBeUnknownEvenThoughRealRedisDeleted() {
        redis.opsForValue().set(key,owner,Duration.ofSeconds(60));
        var transport=spy(redis);
        doAnswer(call->{call.callRealMethod();throw new RedisConnectionFailureException("qa lost reply after Redis delete");})
                .when(transport).execute(any(RedisScript.class),anyList(),any());
        assertThatThrownBy(()->createService(transport).releaseLock(table,owner,tenant,branch))
                .isInstanceOf(TableLockService.LockStoreUnavailableException.class);
        assertThat(redis.hasKey(key)).isFalse();verifyNoInteractions(publisher);
        service.releaseLock(table,owner,tenant,branch);verifyNoInteractions(publisher);
    }
    @Test void actualRedisCommandFailureDoesNotClaimOwnershipOrPublish() {
        redis.opsForList().leftPush(key,"qa-wrong-type");
        assertThatThrownBy(()->service.acquireLock(table,owner,tenant,branch)).isInstanceOf(TableLockService.LockStoreUnavailableException.class);
        assertThatThrownBy(()->service.releaseLock(table,owner,tenant,branch)).isInstanceOf(TableLockService.LockStoreUnavailableException.class);
        assertThat(redis.opsForList().size(key)).isEqualTo(1);verifyNoInteractions(publisher);
    }
}
