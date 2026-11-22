package com.bf.order.security;

import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.bf.order.OrderServiceApplication;
import com.bf.order.api.OrderResourceAccess;
import com.bf.order.context.OrderScopeContext;
import com.bf.order.persistence.OrderDatabaseRoleGuard;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.context.WebApplicationContext;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** The handler lives only in test sources. These are foundation checks, not Order business API coverage. */
@SpringBootTest(classes = OrderServiceApplication.class, properties = {
    "order.gateway-secret=qa-gateway-only", "spring.flyway.enabled=false",
    "spring.datasource.url=jdbc:postgresql://127.0.0.1:1/order_us19_test",
    "spring.datasource.username=unused", "spring.datasource.password=unused"
})
@Import(OrderSecurityHttpTest.Probe.class)
class OrderSecurityHttpTest {
    private static final String ROOT = "/api/v1/orders/_foundation_test";
    @Autowired WebApplicationContext context;
    @MockitoBean OrderDatabaseRoleGuard guard;
    @MockitoBean com.bf.order.persistence.OrderSchemaGuard schemaGuard;
    MockMvc mvc;
    final UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), user = UUID.randomUUID();

    @BeforeEach void setup() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        OrderScopeContext.clear(); SecurityContextHolder.clearContext();
    }

    MockHttpServletRequestBuilder trusted(String path) {
        return get(path).header("X-Internal-Secret", "qa-gateway-only")
            .header("X-Tenant-Id", tenant).header("X-Branch-Id", branch)
            .header("X-User-Id", user).header("X-User-Role", "CASHIER");
    }

    @Test void realApplicationHasNoCommonIdentityFiltersOrBusinessControllers() {
        assertThat(context.getBeansOfType(TenantContextFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(InternalAuthFilter.class)).isEmpty();
        assertThat(context.getBeansOfType(org.springframework.security.web.SecurityFilterChain.class)).hasSize(1);
    }

    @Test void rejectsForgedHeadersAndBearerFallback() throws Exception {
        mvc.perform(get(ROOT).header("X-Tenant-Id",tenant).header("X-Branch-Id",branch)
            .header("X-User-Id",user).header("X-User-Role","OWNER").header("Authorization","Bearer not-a-token"))
            .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.errors.errorCode").value("UNAUTHENTICATED"));
        mvc.perform(trusted(ROOT).header("X-Internal-Secret", "wrong").with(q -> {
            q.removeHeader("X-Internal-Secret"); q.addHeader("X-Internal-Secret","wrong"); return q;
        })).andExpect(status().isUnauthorized());
    }

    @Test void rejectsMissingMalformedAndNoncanonicalIdentityFields() throws Exception {
        for (String name : new String[]{"X-Tenant-Id","X-Branch-Id","X-User-Id","X-User-Role"}) {
            mvc.perform(trusted(ROOT).with(q -> { q.removeHeader(name); return q; })).andExpect(status().isUnauthorized());
            mvc.perform(trusted(ROOT).with(q -> { q.removeHeader(name);q.addHeader(name,"invalid");return q; }))
                .andExpect(status().isUnauthorized());
            assertThat(OrderScopeContext.current()).isNull();
            assertThat(TenantContextHolder.getTenantId()).isNull();
        }
        mvc.perform(trusted(ROOT).with(q -> {q.removeHeader("X-Tenant-Id");q.addHeader("X-Tenant-Id","1-1-1-1-1");return q;}))
            .andExpect(status().isUnauthorized());
    }

    @Test void setsTrustedIdentityAndIgnoresQueryScopeThenClearsEverything() throws Exception {
        mvc.perform(trusted(ROOT).param("tenantId",UUID.randomUUID().toString()).param("branchId",UUID.randomUUID().toString()))
            .andExpect(status().isOk()).andExpect(jsonPath("$.tenantId").value(tenant.toString()))
            .andExpect(jsonPath("$.branchId").value(branch.toString())).andExpect(jsonPath("$.userId").value(user.toString()));
        assertThat(OrderScopeContext.current()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(org.slf4j.MDC.get("tenantId")).isNull();
        mvc.perform(get(ROOT)).andExpect(status().isUnauthorized());
    }

    @Test void internalAndUnauthorizedRolePathsStayClosed() throws Exception {
        mvc.perform(trusted("/internal/orders/test")).andExpect(status().isForbidden());
        mvc.perform(trusted(ROOT).with(q->{q.removeHeader("X-User-Role");q.addHeader("X-User-Role","KITCHEN");return q;}))
            .andExpect(status().isForbidden());
        mvc.perform(trusted(ROOT+"/owner")).andExpect(status().isForbidden());
    }

    @Test void internalV1OrdersSetsTenantBranchScopeWithoutUserIdentityAndClearsAfter() throws Exception {
        String internalPath = "/internal/v1/orders/_foundation_internal";
        mvc.perform(get(internalPath).header("X-Internal-Secret", "qa-gateway-only")
                .header("X-Tenant-Id", tenant).header("X-Branch-Id", branch))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.tenantId").value(tenant.toString()))
            .andExpect(jsonPath("$.branchId").value(branch.toString()));
        assertThat(OrderScopeContext.current()).isNull();
        assertThat(OrderScopeContext.currentTenantBranch()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(org.slf4j.MDC.get("tenantId")).isNull();

        mvc.perform(get(internalPath).header("X-Internal-Secret", "wrong")
                .header("X-Tenant-Id", tenant).header("X-Branch-Id", branch))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(internalPath).header("X-Internal-Secret", "qa-gateway-only")
                .header("X-Tenant-Id", tenant))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(internalPath).header("X-Internal-Secret", "qa-gateway-only")
                .header("X-Branch-Id", branch))
            .andExpect(status().isUnauthorized());
        mvc.perform(get(internalPath).header("X-Internal-Secret", "qa-gateway-only")
                .header("X-Tenant-Id", "not-a-uuid").header("X-Branch-Id", branch))
            .andExpect(status().isUnauthorized());
        assertThat(OrderScopeContext.currentTenantBranch()).isNull();
    }

    @Test void exceptionAndInvalidEarlyRequestDoNotLeakPreviousThreadIdentity() throws Exception {
        // The shared advice now resolves controller failures into an envelope;
        // identity cleanup must still run on this handled exception path.
        mvc.perform(trusted(ROOT+"/fail")).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(result -> assertThat(result.getResolvedException()).isInstanceOf(IllegalStateException.class));
        assertThat(OrderScopeContext.current()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        TenantContextHolder.setTenantId(tenant);
        mvc.perform(trusted(ROOT).with(q->{q.removeHeader("X-Branch-Id");return q;})).andExpect(status().isUnauthorized());
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test void scopedMissingResourceIs404AndLogsNoCredentials() throws Exception {
        var logger=(ch.qos.logback.classic.Logger)org.slf4j.LoggerFactory.getLogger(OrderResourceAccess.class);
        var appender=new ch.qos.logback.core.read.ListAppender<ch.qos.logback.classic.spi.ILoggingEvent>();
        appender.start();logger.addAppender(appender);
        try {
            mvc.perform(trusted(ROOT+"/missing")).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.errors.errorCode").value("RESOURCE_NOT_FOUND"));
            assertThat(appender.list).hasSize(1);
            assertThat(appender.list.getFirst().getFormattedMessage()).contains(tenant.toString(),branch.toString())
                .doesNotContain("qa-gateway-only","Bearer");
        } finally {logger.detachAppender(appender);appender.stop();}
    }

    @RestController
    static class Probe {
        @GetMapping(ROOT) Map<String,String> scope() {
            var identity=OrderScopeContext.require();
            assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(identity);
            return Map.of("tenantId",identity.tenantId().toString(),"branchId",identity.branchId().toString(),"userId",identity.userId().toString());
        }
        @GetMapping(ROOT+"/owner") @PreAuthorize("hasRole('OWNER')") String owner(){return "owner";}
        @GetMapping(ROOT+"/fail") String fail(){throw new IllegalStateException("fixture failure");}
        @GetMapping(ROOT+"/missing") String missing(){throw OrderResourceAccess.missing(UUID.randomUUID());}
        @GetMapping("/internal/v1/orders/_foundation_internal") Map<String,String> internalScope() {
            var scope = OrderScopeContext.requireTenantBranch();
            assertThat(OrderScopeContext.current()).isNull();
            assertThat(SecurityContextHolder.getContext().getAuthentication().getPrincipal()).isEqualTo(scope);
            return Map.of("tenantId", scope.tenantId().toString(), "branchId", scope.branchId().toString());
        }
    }
}
