package com.bf.recipe.multitenancy;

import com.bf.common.multitenancy.TenantContextHolder;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.io.IOException;
import java.time.Instant;
import java.util.Collections;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: TenantContextFilter")
class TenantContextFilterTest {

    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();
    private TenantContextFilter filter;

    @Mock
    private FilterChain filterChain;

    @BeforeEach
    void setUp() {
        filter = new TenantContextFilter(objectMapper);
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    private void setSecurityContextJwt(UUID tenantId) {
        Jwt jwt = new Jwt(
                "mock-token",
                Instant.now(),
                Instant.now().plusSeconds(3600),
                Map.of("alg", "RS256"),
                Map.of("sub", "user-123", "tenant_id", tenantId.toString(), "role", "OWNER")
        );
        JwtAuthenticationToken authentication = new JwtAuthenticationToken(jwt, Collections.emptyList());
        SecurityContextHolder.getContext().setAuthentication(authentication);
    }

    @Test
    @DisplayName("Gán Tenant ID từ header X-Tenant-Id khi không có JWT")
    void shouldBindTenantIdFromHeaderWhenNoJwt() throws ServletException, IOException {
        UUID expectedTenant = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TenantContextFilter.TENANT_HEADER, expectedTenant.toString());
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            assertThat(TenantContextHolder.getTenantId()).isEqualTo(expectedTenant);
        });

        // Đảm bảo context được dọn dẹp sau khi filter hoàn tất
        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    @Test
    @DisplayName("Gán Tenant ID từ JWT claim 'tenant_id' khi không có header X-Tenant-Id")
    void shouldBindTenantIdFromJwtWhenNoHeader() throws ServletException, IOException {
        UUID expectedTenant = UUID.randomUUID();
        setSecurityContextJwt(expectedTenant);

        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, (req, res) -> {
            assertThat(TenantContextHolder.getTenantId()).isEqualTo(expectedTenant);
        });

        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    @Test
    @DisplayName("Cho phép truy cập khi header X-Tenant-Id và JWT tenant_id hoàn toàn trùng khớp")
    void shouldAllowWhenHeaderAndJwtMatch() throws ServletException, IOException {
        UUID expectedTenant = UUID.randomUUID();
        setSecurityContextJwt(expectedTenant);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TenantContextFilter.TENANT_HEADER, expectedTenant.toString());
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        verify(filterChain).doFilter(request, response);
        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
    }

    @Test
    @DisplayName("Chặn HTTP 403 Forbidden khi phát hiện giả mạo: header X-Tenant-Id khác với JWT tenant_id")
    void shouldRejectWith403WhenHeaderAndJwtMismatch() throws ServletException, IOException {
        UUID tokenTenant = UUID.randomUUID();
        UUID spoofedTenant = UUID.randomUUID();
        setSecurityContextJwt(tokenTenant);

        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TenantContextFilter.TENANT_HEADER, spoofedTenant.toString());
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_FORBIDDEN);
        assertThat(response.getContentAsString()).contains("Cross-tenant access denied");
        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    @Test
    @DisplayName("Chặn HTTP 400 Bad Request khi header X-Tenant-Id sai định dạng UUID")
    void shouldRejectWith400WhenHeaderFormatInvalid() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TenantContextFilter.TENANT_HEADER, "invalid-uuid-string");
        MockHttpServletResponse response = new MockHttpServletResponse();

        filter.doFilter(request, response, filterChain);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_BAD_REQUEST);
        assertThat(response.getContentAsString()).contains("Invalid X-Tenant-Id format");
        assertThat(TenantContextHolder.getTenantId()).isNull();
    }
}
