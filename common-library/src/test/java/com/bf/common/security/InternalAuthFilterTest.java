package com.bf.common.security;

import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.servlet.ServletException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

class InternalAuthFilterTest {
    private static final String SECRET = "qa-common-delegation-only";

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
        TenantContextHolder.clear();
    }

    private MockHttpServletRequest delegated(String supplied) {
        var request = new MockHttpServletRequest();
        request.addHeader("X-User-Id", "qa-user");
        request.addHeader("X-User-Role", "OWNER");
        if (supplied != null) request.addHeader("X-Internal-Secret", supplied);
        return request;
    }

    private void assertDenied(InternalAuthFilter filter, MockHttpServletRequest request) throws Exception {
        var response = new MockHttpServletResponse();
        InternalAuthFilter.setAuthenticationContext("stale-user", "OWNER");
        filter.doFilter(request, response, (q, r) -> {
            throw new AssertionError("Invalid authority must not reach downstream");
        });
        assertThat(response.getStatus()).isEqualTo(401);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(response.getContentAsString()).doesNotContain(SECRET);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "\t"})
    void missingOrBlankConfigurationNeverAuthenticatesHeaders(String expected) throws Exception {
        assertDenied(new InternalAuthFilter(null, expected), delegated(SECRET));
        assertDenied(new InternalAuthFilter(null, expected), delegated(null));
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {" ", "wrong-qa-credential"})
    void missingOrInvalidPresentedCredentialFailsClosed(String supplied) throws Exception {
        assertDenied(new InternalAuthFilter(null, SECRET), delegated(supplied));
    }

    @Test
    void convenienceConstructorsDoNotSupplyLegacyCredential() throws Exception {
        assertDenied(new InternalAuthFilter(), delegated("bf-internal-secret-token-2026"));
        assertDenied(new InternalAuthFilter(mock(JwtDirectAuthenticator.class)), delegated(null));
    }

    @Test
    void duplicateCredentialIsDenied() throws Exception {
        var request = delegated(SECRET);
        request.addHeader("X-Internal-Secret", "other-qa-credential");
        assertDenied(new InternalAuthFilter(null, SECRET), request);
    }

    @Test
    void validDelegationPreservesIdentityAndScopeThenCleansUpOnFailure() {
        var tenant = UUID.randomUUID();
        var branch = UUID.randomUUID();
        var request = delegated(SECRET);
        request.addHeader("X-Tenant-Id", tenant);
        request.addHeader("X-Branch-Id", branch);
        var filter = new InternalAuthFilter(null, SECRET);
        assertThatThrownBy(() -> new TenantContextFilter().doFilter(request, new MockHttpServletResponse(),
                (q, r) -> filter.doFilter(q, r, (authenticated, response) -> {
                    var authentication = SecurityContextHolder.getContext().getAuthentication();
                    assertThat(authentication.isAuthenticated()).isTrue();
                    assertThat(authentication.getName()).isEqualTo("qa-user");
                    assertThat(authentication.getAuthorities()).extracting("authority").containsExactly("ROLE_OWNER");
                    assertThat(TenantContextHolder.getTenantId()).isEqualTo(tenant);
                    assertThat(TenantContextHolder.getBranchId()).isEqualTo(branch);
                    throw new ServletException("qa downstream failure");
                }))).isInstanceOf(ServletException.class);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
    }

    @Test
    void directJwtWorksWithoutGatewaySecretAndCleansTokenScope() throws Exception {
        var tenant = UUID.randomUUID();
        JwtDirectAuthenticator direct = token -> {
            assertThat(token).isEqualTo("qa-bearer");
            InternalAuthFilter.setAuthenticationContext("signed-user", "CASHIER");
            TenantContextHolder.setTenantId(tenant);
            return true;
        };
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer qa-bearer");
        var reached = new AtomicBoolean();
        new InternalAuthFilter(direct, " ").doFilter(request, new MockHttpServletResponse(), (q, r) -> {
            assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("signed-user");
            assertThat(TenantContextHolder.getTenantId()).isEqualTo(tenant);
            reached.set(true);
        });
        assertThat(reached).isTrue();
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    @Test
    void directJwtFalseReturnRetainsItsTenantCleanupMeaning() throws Exception {
        var existingTenant = UUID.randomUUID();
        TenantContextHolder.setTenantId(existingTenant);
        var request = new MockHttpServletRequest();
        request.addHeader("Authorization", "Bearer qa-global-bearer");
        new InternalAuthFilter(token -> {
            InternalAuthFilter.setAuthenticationContext("platform-user", "SUPER_ADMIN");
            return false;
        }, null).doFilter(request, new MockHttpServletResponse(), (q, r) ->
                assertThat(SecurityContextHolder.getContext().getAuthentication().getName()).isEqualTo("platform-user"));
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isEqualTo(existingTenant);
    }

    @Test
    void invalidDelegationDoesNotFallBackToBearer() throws Exception {
        var direct = mock(JwtDirectAuthenticator.class);
        var request = delegated("wrong-qa-credential");
        request.addHeader("Authorization", "Bearer qa-bearer");
        assertDenied(new InternalAuthFilter(direct, SECRET), request);
        verifyNoInteractions(direct);
    }

    @Test
    void anonymousServiceTransportDoesNotCreateEmployeeAuthority() throws Exception {
        var request = new MockHttpServletRequest();
        request.addHeader("X-Internal-Secret", "qa-service-only");
        new InternalAuthFilter(null, SECRET).doFilter(request, new MockHttpServletResponse(), (q, r) ->
                assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull());
    }
}
