package com.bf.auth.security;

import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.service.AccessVerificationService;
import com.bf.auth.exception.RevocationOperationException;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import com.nimbusds.jwt.JWTClaimsSet;
import java.util.function.Consumer;
import com.bf.auth.config.RsaJwtDirectAuthenticatorTest.Tokens;
import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.boot.web.servlet.ServletRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.Ordered;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.when;
import static org.mockito.ArgumentMatchers.anyString;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1",
        "spring.threads.virtual.enabled=false", "security.internal.secret-key=test-direct-delegation-only",
        "spring.datasource.url=jdbc:h2:mem:directscope;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
})
@ActiveProfiles("test")
@Import(DirectJwtScopeHttpIntegrationTest.ProbeConfiguration.class)
@DirtiesContext
class DirectJwtScopeHttpIntegrationTest {
    private final Set<String> issued=ConcurrentHashMap.newKeySet();
    private static final Tokens TOKENS = new Tokens();
    private static final String PATH = "/api/v1/auth/direct-scope-probe";
    private final UUID foreignTenant = UUID.randomUUID();
    @LocalServerPort int port;
    @Autowired JdbcTemplate jdbc;
    @Autowired Probe probe;
    @Autowired Observer observer;
    @MockitoBean RsaKeyProvider keys;
    @MockitoBean StringRedisTemplate redis;
    @MockitoBean AccessVerificationService authority;

    @BeforeEach
    void setup() throws Exception {
        when(keys.getPublicKey()).thenReturn(TOKENS.key.toRSAPublicKey());
        when(keys.getPrivateKey()).thenReturn(TOKENS.key.toRSAPrivateKey());
        // This fixture exercises actual RSA, scope isolation and worker cleanup. PostgreSQL
        // authority is exercised by the separate actual-provider suite.
        when(authority.verify(anyString(),anyString(),anyString(),anyString())).thenAnswer(call -> {
            String token=call.getArgument(0),method=call.getArgument(1),path=call.getArgument(2),profile=call.getArgument(3);
            if(!issued.contains(token) || !"GET".equals(method) || !PATH.equals(path) || !"AUTH".equals(profile)) throw new RevocationOperationException(401);
            return new AccessVerificationService.Decision(AccessVerificationService.digest(token),
                    AccessVerificationService.digest(method+"\n"+path+"\n"+profile),1000);
        });
        jdbc.execute("create table if not exists ar04_probe_rows(tenant_id uuid primary key, marker varchar(40))");
        jdbc.update("delete from ar04_probe_rows");
        jdbc.update("insert into ar04_probe_rows values (?,?)", TOKENS.tenant, "signed-tenant-A");
        jdbc.update("insert into ar04_probe_rows values (?,?)", foreignTenant, "foreign-tenant-B");
        probe.queries.set(0);
    }

    record Result(HttpResponse<String> response, long worker) { }
    record Cleanup(long worker, boolean clean) { }

    static final class Observer extends OncePerRequestFilter {
        final Map<String, CompletableFuture<Cleanup>> clean = new ConcurrentHashMap<>();

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            try {
                chain.doFilter(request, response);
            } finally {
                String id = request.getHeader("X-Probe-Id");
                CompletableFuture<Cleanup> completion = id == null ? null : clean.get(id);
                if (completion != null) {
                    completion.complete(new Cleanup(Thread.currentThread().threadId(), TenantContextHolder.getTenantId() == null
                            && TenantContextHolder.getBranchId() == null && !TenantContextHolder.isSystemScope()
                            && SecurityContextHolder.getContext().getAuthentication() == null));
                }
            }
        }
    }

    static final class Probe extends HttpServlet {
        final JdbcTemplate jdbc;
        final AtomicInteger queries = new AtomicInteger();

        Probe(JdbcTemplate jdbc) { this.jdbc = jdbc; }

        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            UUID tenant = TenantContextHolder.getTenantId();
            String marker = "global";
            if (tenant != null) {
                queries.incrementAndGet();
                marker = jdbc.queryForObject("select marker from ar04_probe_rows where tenant_id=?", String.class, tenant);
            }
            Authentication auth = SecurityContextHolder.getContext().getAuthentication();
            response.setHeader("X-Probe-Worker", Long.toString(Thread.currentThread().threadId()));
            response.getWriter().write(auth.getName() + "|" + tenant + "|" + TenantContextHolder.getBranchId()
                    + "|" + auth.getAuthorities() + "|" + marker);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfiguration {
        @Bean Observer directScopeObserver() { return new Observer(); }
        @Bean Probe directScopeProbe(JdbcTemplate jdbc) { return new Probe(jdbc); }
        @Bean FilterRegistrationBean<Observer> directScopeObserverRegistration(Observer observer) {
            FilterRegistrationBean<Observer> result = new FilterRegistrationBean<>(observer);
            result.setOrder(Ordered.HIGHEST_PRECEDENCE + 4);
            return result;
        }
        @Bean ServletRegistrationBean<Probe> directScopeServlet(Probe probe) {
            return new ServletRegistrationBean<>(probe, PATH);
        }
    }

    private Result request(HttpClient http, String token, Map<String, String> headers, int status) throws Exception {
        String id = UUID.randomUUID().toString();
        CompletableFuture<Cleanup> clean = new CompletableFuture<>();
        observer.clean.put(id, clean);
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH))
                    .timeout(Duration.ofSeconds(10)).header("X-Probe-Id", id);
            if (token != null) { request.header("Authorization", "Bearer " + token); }
            headers.forEach(request::header);
            HttpResponse<String> response = http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
            Cleanup observed = clean.get(10, TimeUnit.SECONDS);
            assertThat(observed.clean()).isTrue();
            assertThat(response.statusCode()).as("Response: %s", response.body()).isEqualTo(status);
            response.headers().firstValue("X-Probe-Worker").ifPresent(worker ->
                    assertThat(Long.parseLong(worker)).isEqualTo(observed.worker()));
            return new Result(response, observed.worker());
        } finally {
            observer.clean.remove(id);
        }
    }

    private String token(Consumer<JWTClaimsSet.Builder> changes) throws Exception {
        String token=TOKENS.token(builder -> {
            builder.jwtID(UUID.randomUUID().toString()).claim("access_version", 1L).claim("security_revision", 0L)
                    .claim("tenant_revision", 0L).claim("access_profile", "STAFF");
            changes.accept(builder);
        });
        issued.add(token);return token;
    }

    private HttpClient client() {
        return HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    }

    @Test
    void signedTenantHeaderConflictIsDeniedBeforeForeignDatabaseRead() throws Exception {
        try (HttpClient http = client()) {
            request(http, token(b -> { }), Map.of("X-Tenant-Id", foreignTenant.toString()), 401);
            assertThat(probe.queries).hasValue(0);
        }
    }

    @Test
    void validJwtAndMatchingHeadersReadOnlyTheSignedTenantRow() throws Exception {
        try (HttpClient http = client()) {
            for (Map<String, String> headers : List.of(Map.<String, String>of(),
                    Map.of("X-Tenant-Id", TOKENS.tenant.toString(), "X-Branch-Id", TOKENS.branch.toString()))) {
                Result result = request(http, token(b -> { }), headers, 200);
                assertThat(result.response().body()).contains(TOKENS.user.toString(), TOKENS.tenant.toString(),
                        TOKENS.branch.toString(), "signed-tenant-A").doesNotContain("foreign-tenant-B");
            }
            assertThat(probe.queries).hasValue(2);
        }
    }

    @Test
    void branchHeadersCannotSupplyOrOverrideSignedBranch() throws Exception {
        try (HttpClient http = client()) {
            request(http, token(b -> { }), Map.of("X-Branch-Id", UUID.randomUUID().toString()), 401);
            request(http, token(b -> b.claim("branch_id", null)), Map.of("X-Branch-Id", TOKENS.branch.toString()), 401);
            Result branchless = request(http, token(b -> b.claim("branch_id", null)), Map.of(), 200);
            assertThat(branchless.response().body()).contains("|null|[ROLE_OWNER]");
            assertThat(probe.queries).hasValue(1);
        }
    }

    @Test
    void invalidCredentialsAndMalformedHeaderNeverReadDatabase() throws Exception {
        try (HttpClient http = client()) {
            request(http, null, Map.of("X-Tenant-Id", TOKENS.tenant.toString()), 401);
            request(http, "malformed-token", Map.of(), 401);
            request(http, TOKENS.token(b -> { }, new Tokens().key), Map.of(), 401);
            request(http, token(b -> b.expirationTime(Date.from(Instant.now().minusSeconds(1)))), Map.of(), 401);
            request(http, token(b -> b.expirationTime(null)), Map.of(), 401);
            request(http, token(b -> b.issuer("wrong-issuer")), Map.of(), 401);
            request(http, token(b -> b.claim("tenant_id", null)), Map.of(), 401);
            request(http, token(b -> { }), Map.of("X-Tenant-Id", "bad-tenant"), 400);
            assertThat(probe.queries).hasValue(0);
        }
    }

    @Test
    void platformAndSupportUseGlobalAndSignedTenantScopesRespectively() throws Exception {
        try (HttpClient http = client()) {
            Result platform = request(http, token(b -> b.claim("role", "SUPER_ADMIN")
                    .claim("access_profile", "ADMIN").claim("is_platform_admin", true).claim("tenant_id", null).claim("branch_id", null)), Map.of(), 200);
            assertThat(platform.response().body()).contains("|null|null|[ROLE_SUPER_ADMIN]|global");
            Result support = request(http, token(b -> b.claim("role", "SUPER_ADMIN")
                    .claim("access_profile", "SUPPORT").claim("support_session_id", UUID.randomUUID().toString())
                    .claim("is_platform_admin", true).claim("is_support_access", true).claim("branch_id", null)), Map.of(), 200);
            assertThat(support.response().body()).contains(TOKENS.tenant.toString(), "signed-tenant-A");
            assertThat(probe.queries).hasValue(1);
        }
    }

    @Test
    void delegatedHeadersAreASeparateCredentialCheckedPath() throws Exception {
        Map<String, String> delegated = Map.of("X-User-Id", TOKENS.user.toString(), "X-User-Role", "OWNER",
                "X-Tenant-Id", TOKENS.tenant.toString(), "X-Branch-Id", TOKENS.branch.toString());
        try (HttpClient http = client()) {
            request(http, token(b -> { }), delegated, 401);
            Map<String, String> trusted = new HashMap<>(delegated);
            trusted.put("X-Internal-Secret", "test-direct-delegation-only");
            request(http, null, trusted, 401);
            assertThat(probe.queries).hasValue(0);
            request(http, token(b -> { }), trusted, 200);
            assertThat(probe.queries).hasValue(1);
        }
    }

    @Test
    void rejectedRequestDoesNotContaminateNextValidRequestOnSameWorker() throws Exception {
        try (HttpClient http = client()) {
            Result before = request(http, token(b -> { }), Map.of(), 200);
            Result denied = request(http, token(b -> { }), Map.of("X-Tenant-Id", foreignTenant.toString()), 401);
            Result after = request(http, token(b -> { }), Map.of(), 200);
            assertThat(before.worker()).isPositive().isEqualTo(after.worker());
            assertThat(denied.worker()).isEqualTo(before.worker());
            assertThat(after.response().body()).contains("signed-tenant-A").doesNotContain("foreign-tenant-B");
            assertThat(probe.queries).hasValue(2);
        }
    }
}
