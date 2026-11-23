package com.bf.auth.security;

import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServlet;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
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
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "server.address=127.0.0.1", "server.tomcat.threads.max=1", "server.tomcat.threads.min-spare=1",
        "spring.threads.virtual.enabled=false",
        "spring.datasource.url=jdbc:h2:mem:scopehttp;DB_CLOSE_DELAY=-1;MODE=PostgreSQL"
})
@ActiveProfiles("test")
@Import(TenantContextFilterHttpIntegrationTest.ProbeConfiguration.class)
@DirtiesContext
class TenantContextFilterHttpIntegrationTest {
    private static final String PATH = "/api/v1/auth/registration/context-probe";
    @LocalServerPort
    int port;
    @Autowired
    Observer observer;
    @Autowired
    TenantContextFilter productionFilter;
    @MockitoBean
    StringRedisTemplate redis;

    record Scope(UUID tenant, UUID branch, boolean system) {
        static Scope current() {
            return new Scope(TenantContextHolder.getTenantId(), TenantContextHolder.getBranchId(),
                    TenantContextHolder.isSystemScope());
        }
    }

    record Observation(long thread, Scope before, Scope after) { }

    static final class Observer extends OncePerRequestFilter {
        final Map<String, CompletableFuture<Observation>> requests = new ConcurrentHashMap<>();

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response,
                                        FilterChain chain) throws ServletException, IOException {
            String id = request.getHeader("X-Probe-Id");
            Scope before = Scope.current();
            try {
                chain.doFilter(request, response);
            } finally {
                CompletableFuture<Observation> completion = id == null ? null : requests.get(id);
                if (completion != null) {
                    completion.complete(new Observation(Thread.currentThread().threadId(), before, Scope.current()));
                }
                // Read-only observer: never clear or set the context on behalf of the production filter.
            }
        }
    }

    static final class ProbeServlet extends HttpServlet {
        @Override
        protected void doGet(HttpServletRequest request, HttpServletResponse response) throws IOException {
            if ("true".equals(request.getParameter("fail"))) {
                throw new IllegalStateException("isolated test failure");
            }
            Scope scope = Scope.current();
            response.setContentType("text/plain");
            response.getWriter().write(scope.tenant() + "|" + scope.branch() + "|" + scope.system());
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class ProbeConfiguration {
        @Bean
        Observer scopeObserver() {
            return new Observer();
        }

        @Bean
        FilterRegistrationBean<Observer> scopeObserverRegistration(Observer observer) {
            FilterRegistrationBean<Observer> registration = new FilterRegistrationBean<>(observer);
            registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 4);
            return registration;
        }

        @Bean
        ServletRegistrationBean<ProbeServlet> scopeProbeServlet() {
            return new ServletRegistrationBean<>(new ProbeServlet(), PATH);
        }
    }

    @Test
    void actualReusedHttpWorkerDoesNotCarryScopeAfterValidationOrDownstreamFailure() throws Exception {
        assertThat(productionFilter.getClass()).isEqualTo(TenantContextFilter.class);
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID branchB = UUID.randomUUID();
        try (HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build()) {
            long worker = exchange(http, tenantA.toString(), "bad-branch", false, 400, null, null);
            assertThat(exchange(http, null, null, false, 200, "null|null|false", worker)).isEqualTo(worker);
            assertThat(exchange(http, tenantB.toString(), branchB.toString(), false, 200,
                    tenantB + "|" + branchB + "|false", worker)).isEqualTo(worker);
            assertThat(exchange(http, tenantB.toString(), branchB.toString(), true, 500, null, worker)).isEqualTo(worker);
            assertThat(exchange(http, null, null, false, 200, "null|null|false", worker)).isEqualTo(worker);
            assertThat(exchange(http, "bad-tenant", null, false, 400, null, worker)).isEqualTo(worker);
            assertThat(exchange(http, null, null, false, 200, "null|null|false", worker)).isEqualTo(worker);
        }
    }

    private long exchange(HttpClient http, String tenant, String branch, boolean fail, int status,
                          String body, Long expectedWorker) throws Exception {
        String id = UUID.randomUUID().toString();
        CompletableFuture<Observation> complete = new CompletableFuture<>();
        observer.requests.put(id, complete);
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + PATH
                    + (fail ? "?fail=true" : ""))).timeout(Duration.ofSeconds(10)).header("X-Probe-Id", id);
            if (tenant != null) {
                request.header(TenantContextFilter.TENANT_HEADER, tenant);
            }
            if (branch != null) {
                request.header(TenantContextFilter.BRANCH_HEADER, branch);
            }
            HttpResponse<String> response = http.send(request.GET().build(), HttpResponse.BodyHandlers.ofString());
            Observation observed = complete.get(10, TimeUnit.SECONDS);
            assertThat(response.statusCode()).isEqualTo(status);
            if (body != null) {
                assertThat(response.body()).isEqualTo(body);
            }
            if (expectedWorker != null) {
                assertThat(observed.thread()).isEqualTo(expectedWorker);
            }
            assertThat(observed.before()).isEqualTo(new Scope(null, null, false));
            assertThat(observed.after()).isEqualTo(new Scope(null, null, false));
            return observed.thread();
        } finally {
            observer.requests.remove(id);
        }
    }
}
