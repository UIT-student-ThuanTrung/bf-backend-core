package com.bf.auth.security;

import com.bf.auth.config.AccessRevocationFilter;
import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.AccessVerificationService;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RevocationHttpIntegrationTest {
    final AccessVerificationService service=mock(AccessVerificationService.class);
    final AccessRevocationFilter filter=new AccessRevocationFilter(service);
    final FilterChain chain=mock(FilterChain.class);
    @Test void protectedHeaderIdentityCannotBypassBearerAdmission() throws Exception {
        var q=new MockHttpServletRequest("GET","/api/v1/platform/tenants");q.addHeader("X-User-Role","SUPER_ADMIN");
        var r=new MockHttpServletResponse();apply(q,r);assertThat(r.getStatus()).isEqualTo(401);verify(chain,never()).doFilter(any(),any());
    }
    @Test void authorityUnavailableIs503AndNeverCallsBusinessChain() throws Exception { denied(503); }
    @Test void revokedCredentialIs401AndNeverCallsBusinessChain() throws Exception { denied(401); }
    @Test void supportEscalationIs403AndNeverCallsBusinessChain() throws Exception { denied(403); }
    void apply(MockHttpServletRequest request, MockHttpServletResponse response) throws Exception {
        new AccessRevocationFilter.AdmissionStart().doFilter(request, response,
                (q, r) -> filter.doFilter(q, r, chain));
    }
    @Test void localAuthenticationCannotExtendOverallAdmissionDeadline() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/v1/platform/tenants");
        request.addHeader("Authorization", "Bearer signed");
        var response = new MockHttpServletResponse();
        new AccessRevocationFilter.AdmissionStart().doFilter(request, response, (q, r) -> {
            assertThat(q.getAttribute(AccessRevocationFilter.ADMISSION_STARTED)).isInstanceOf(Long.class);
            q.setAttribute(AccessRevocationFilter.ADMISSION_STARTED, System.nanoTime() - 2_000_000_000L);
            filter.doFilter(q, r, chain);
        });
        assertThat(response.getStatus()).isEqualTo(503);
        verify(chain, never()).doFilter(any(), any());
        verify(service, never()).verify(any(), any(), any(), any());
    }
    void denied(int status) throws Exception {
        var q=new MockHttpServletRequest("GET","/api/v1/platform/tenants");q.addHeader("Authorization","Bearer signed");
        when(service.verify(any(),any(),any(),any())).thenThrow(new RevocationOperationException(status));
        var r=new MockHttpServletResponse();apply(q,r);assertThat(r.getStatus()).isEqualTo(status);verify(chain,never()).doFilter(any(),any());
    }
    @Test void logoutReplayExceptionIsLimitedToExactLogoutOperation() throws Exception {
        var q=new MockHttpServletRequest("POST","/api/v1/auth/logout");var r=new MockHttpServletResponse();apply(q,r);
        verify(chain).doFilter(q,r);verify(service,never()).verify(any(),any(),any(),any());
    }
}
