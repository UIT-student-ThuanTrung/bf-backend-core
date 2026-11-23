package com.bf.table.security;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.entity.Area;
import com.bf.table.entity.DiningTable;
import com.bf.table.repository.AreaRepository;
import com.bf.table.repository.DiningTableRepository;
import com.bf.table.service.TableRealtimePublisher;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.json.JsonMapper;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;

/** Real HTTP/auth/service/H2 table lookup and owned Redis. Only the realtime sink is mocked. */
@Tag("redis-lock")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "security.internal.secret-key=qa-table-lock-only",
        "spring.datasource.url=jdbc:h2:mem:lockhttp;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
})
@ActiveProfiles("test")
@DirtiesContext
@SuppressWarnings({"rawtypes", "unchecked"})
class TableLockSecurityHttpIntegrationTest {
    @LocalServerPort int port;
    @Autowired AreaRepository areas;
    @Autowired DiningTableRepository tables;
    @MockitoSpyBean StringRedisTemplate redis;
    @MockitoBean TableRealtimePublisher publisher;
    private final UUID tenant=UUID.randomUUID(), branch=UUID.randomUUID(), owner=UUID.randomUUID(), other=UUID.randomUUID();
    private UUID table;
    private String key;
    private static final JsonMapper JSON=JsonMapper.builder().findAndAddModules().build();

    @DynamicPropertySource
    static void ownedRedis(DynamicPropertyRegistry registry) {
        if (!"127.0.0.1".equals(System.getenv("TABLE_LOCK_TEST_REDIS_HOST"))
                || !System.getenv().getOrDefault("TABLE_LOCK_TEST_RUN_ID", "").matches("[a-f0-9]{32}")) {
            throw new IllegalStateException("Owned fixture required");
        }
        registry.add("spring.data.redis.host", () -> "127.0.0.1");
        registry.add("spring.data.redis.port", () -> Integer.parseInt(System.getenv("TABLE_LOCK_TEST_REDIS_PORT")));
        registry.add("spring.data.redis.password", () -> System.getenv("TABLE_LOCK_TEST_REDIS_PASSWORD"));
    }

    @BeforeEach void fixture() {
        TenantContextHolder.setTenantId(tenant);TenantContextHolder.setBranchId(branch);
        try {
            var area=areas.saveAndFlush(Area.builder().tenantId(tenant).branchId(branch).areaCode("A").areaName("A").build());
            table=tables.saveAndFlush(DiningTable.builder().tenantId(tenant).branchId(branch).area(area)
                    .tableCode("T").tableName("T").build()).getId();
        } finally { TenantContextHolder.clear(); }
        key="table:lock:"+tenant+":"+branch+":"+table;
        clearInvocations(publisher);
    }
    @AfterEach void cleanup() { if(key!=null) redis.delete(key);TenantContextHolder.clear(); }

    private HttpResponse<String> call(String method, String query, String body, UUID actor) throws Exception {
        return send(method,query,body,actor.toString(),"CASHIER",tenant,branch,"qa-table-lock-only");
    }
    private HttpResponse<String> send(String method,String query,String body,String actor,String role,
            UUID scopedTenant,UUID scopedBranch,String secret) throws Exception {
        try(var http=HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build()) {
            var request=HttpRequest.newBuilder(URI.create("http://127.0.0.1:"+port+"/api/v1/tables/"+table+"/lock"+query))
                    .timeout(Duration.ofSeconds(15));
            if(scopedTenant!=null)request.header("X-Tenant-Id",scopedTenant.toString());
            if(scopedBranch!=null)request.header("X-Branch-Id",scopedBranch.toString());
            if(secret!=null)request.header("X-Internal-Secret",secret);
            if(actor!=null)request.header("X-User-Id",actor);
            if(role!=null)request.header("X-User-Role",role);
            if(body!=null) request.header("Content-Type","application/json");
            return http.send(request.method(method,body==null?HttpRequest.BodyPublishers.noBody():HttpRequest.BodyPublishers.ofString(body)).build(),HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test void omittedLegacyOwnerCannotUnlockAnotherUsersLock() throws Exception {
        redis.opsForValue().set(key,owner.toString(),Duration.ofSeconds(60));
        var response=call("DELETE","",null,other);
        assertThat(response.statusCode()).as("HTTP %s; actual Redis holder after request=%s",response.body(),redis.opsForValue().get(key)).isEqualTo(403);
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner.toString());
        verify(publisher,never()).broadcastTableUnlocked(any(),any(),any());
    }

    @Test void spoofedQueryCannotUnlockAnotherUsersLock() throws Exception {
        redis.opsForValue().set(key,owner.toString(),Duration.ofSeconds(60));
        var response=call("DELETE","?lockedBy="+owner,null,other);
        assertThat(response.statusCode()).as("HTTP %s; actual Redis holder after request=%s",response.body(),redis.opsForValue().get(key)).isEqualTo(403);
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner.toString());
        verify(publisher,never()).broadcastTableUnlocked(any(),any(),any());
    }

    @Test void lockOwnerComesFromPrincipalRatherThanClientDeviceLabel() throws Exception {
        var response=call("POST","",JSON.writeValueAsString(Map.of("lockedBy","old-device-label")),owner);
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(JSON.readTree(response.body()).at("/data/lockedBy").asText()).as("Stored Redis owner=%s",redis.opsForValue().get(key)).isEqualTo(owner.toString());
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner.toString());
        verify(publisher).broadcastTableLocked(tenant,branch,table,owner.toString());
    }

    @Test void allExistingRolesCanRenewAcrossDevicesAndReleaseWithoutLegacyAuthority() throws Exception {
        for(String role:List.of("OWNER","MANAGER","CASHIER","WAITER")) {
            var first=send("POST","",JSON.writeValueAsString(Map.of("lockedBy","device-one")),owner.toString(),role,tenant,branch,"qa-table-lock-only");
            assertThat(first.statusCode()).isEqualTo(200);
            assertThat(JSON.readTree(first.body()).at("/data/expiresInSeconds").asLong()).isEqualTo(60);
            redis.expire(key,Duration.ofSeconds(5));
            assertThat(send("POST","",JSON.writeValueAsString(Map.of("lockedBy",other.toString())),owner.toString(),role,tenant,branch,"qa-table-lock-only").statusCode()).isEqualTo(200);
            assertThat(redis.getExpire(key,TimeUnit.MILLISECONDS)).isGreaterThan(5000L).isLessThanOrEqualTo(60000L);
            assertThat(send("DELETE","?lockedBy=",null,owner.toString(),role,tenant,branch,"qa-table-lock-only").statusCode()).isEqualTo(200);
            assertThat(send("DELETE","",null,owner.toString(),role,tenant,branch,"qa-table-lock-only").statusCode()).isEqualTo(200);
        }
        verify(publisher,times(4)).broadcastTableLocked(tenant,branch,table,owner.toString());
        verify(publisher,times(4)).broadcastTableUnlocked(tenant,branch,table);
        assertThat(redis.hasKey(key)).isFalse();
    }

    @Test void ownerAndManagerCannotForceForeignLockOrRenewIt() throws Exception {
        redis.opsForValue().set(key,owner.toString(),Duration.ofSeconds(60));
        for(String role:List.of("OWNER","MANAGER","CASHIER","WAITER")) {
            assertThat(send("DELETE","?lockedBy="+owner,null,other.toString(),role,tenant,branch,"qa-table-lock-only").statusCode()).isEqualTo(403);
            assertThat(send("POST","",JSON.writeValueAsString(Map.of("lockedBy",owner.toString())),other.toString(),role,tenant,branch,"qa-table-lock-only").statusCode()).isEqualTo(409);
        }
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner.toString());verifyNoInteractions(publisher);
    }

    @Test void invalidCredentialsIdentityAndRoleNeverExecuteLockCommands() throws Exception {
        assertThat(send("DELETE","",null,null,null,tenant,branch,null).statusCode()).isEqualTo(401);
        for(String secret:new String[]{null,"wrong-qa-secret"}) {
            assertThat(send("DELETE","",null,owner.toString(),"CASHIER",tenant,branch,secret).statusCode()).isEqualTo(401);
        }
        for(String actor:new String[]{null,"invalid-user"}) {
            assertThat(send("DELETE","",null,actor,"CASHIER",tenant,branch,"qa-table-lock-only").statusCode()).isEqualTo(403);
        }
        assertThat(send("DELETE","",null,owner.toString(),"KITCHEN",tenant,branch,"qa-table-lock-only").statusCode()).isEqualTo(403);
        assertNoLockCommands();
    }

    @Test void scopeCannotBeSelectedByClientAndForeignRowsAreNotReached() throws Exception {
        assertThat(send("DELETE","?branchId="+branch,null,owner.toString(),"OWNER",tenant,null,"qa-table-lock-only").statusCode()).isEqualTo(403);
        assertThat(send("DELETE","?branchId="+UUID.randomUUID(),null,owner.toString(),"MANAGER",tenant,branch,"qa-table-lock-only").statusCode()).isEqualTo(403);
        assertThat(send("DELETE","",null,owner.toString(),"CASHIER",null,branch,"qa-table-lock-only").statusCode()).isEqualTo(403);
        assertThat(send("DELETE","",null,owner.toString(),"CASHIER",UUID.randomUUID(),branch,"qa-table-lock-only").statusCode()).isEqualTo(404);
        assertThat(send("DELETE","",null,owner.toString(),"CASHIER",tenant,UUID.randomUUID(),"qa-table-lock-only").statusCode()).isEqualTo(404);
        assertNoLockCommands();
    }

    private void assertNoLockCommands() {
        verify(redis,never()).execute(any(RedisScript.class),anyList(),any(),any());
        verify(redis,never()).execute(any(RedisScript.class),anyList(),any());
        verifyNoInteractions(publisher);
    }

    @Test void legacyRequiredBodyValidationRemains() throws Exception {
        assertThat(call("POST","","{}",owner).statusCode()).isEqualTo(400);
        assertThat(call("POST","",JSON.writeValueAsString(Map.of("lockedBy","")),owner).statusCode()).isEqualTo(400);
        assertNoLockCommands();
    }

    @Test void unknown503CanFollowAnActualRedisCommitAndSafeRetryRenews() throws Exception {
        doAnswer(invocation->{invocation.callRealMethod();throw new RedisConnectionFailureException("qa response lost after commit");})
                .when(redis).execute(any(RedisScript.class),anyList(),any(),any());
        var response=call("POST","",JSON.writeValueAsString(Map.of("lockedBy","legacy-device")),owner);
        assertThat(response.statusCode()).isEqualTo(503);
        assertThat(response.body()).contains("unknown","may have applied").doesNotContain("Temporary table lock");
        assertThat(redis.opsForValue().get(key)).isEqualTo(owner.toString());verifyNoInteractions(publisher);
        reset(redis);
        assertThat(call("POST","",JSON.writeValueAsString(Map.of("lockedBy","device-two")),owner).statusCode()).isEqualTo(200);
        verifyNoInteractions(publisher);
    }

    @Test void unknownRelease503DoesNotAssertRollbackAndRetryAbsentIsSafe() throws Exception {
        redis.opsForValue().set(key,owner.toString(),Duration.ofSeconds(60));
        doAnswer(invocation->{invocation.callRealMethod();throw new RedisConnectionFailureException("qa response lost after delete");})
                .when(redis).execute(any(RedisScript.class),anyList(),any());
        assertThat(call("DELETE","",null,owner).statusCode()).isEqualTo(503);
        assertThat(redis.hasKey(key)).isFalse();verifyNoInteractions(publisher);
        reset(redis);
        assertThat(call("DELETE","",null,owner).statusCode()).isEqualTo(200);verifyNoInteractions(publisher);
    }

    @Test void actualRedisCommandErrorReturns503WithoutChangingDbOrPublishing() throws Exception {
        redis.opsForList().leftPush(key,"qa-wrong-type");
        assertThat(call("POST","",JSON.writeValueAsString(Map.of("lockedBy","device")),owner).statusCode()).isEqualTo(503);
        assertThat(call("DELETE","",null,owner).statusCode()).isEqualTo(503);
        assertThat(redis.opsForList().size(key)).isEqualTo(1);verifyNoInteractions(publisher);
        TenantContextHolder.setTenantId(tenant);TenantContextHolder.setBranchId(branch);
        try {
            var row=tables.findByIdAndTenantIdAndBranchId(table,tenant,branch).orElseThrow();
            assertThat(row.getStatus().name()).isEqualTo("AVAILABLE");assertThat(row.getVersion()).isZero();
            assertThat(row.getCurrentOrderId()).isNull();
        } finally {TenantContextHolder.clear();}
    }
}
