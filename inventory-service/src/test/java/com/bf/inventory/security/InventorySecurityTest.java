package com.bf.inventory.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.fail;

import jakarta.servlet.ServletException;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.UUID;

class InventorySecurityTest {
    @Test
    void onlyDedicatedCallerCanChangeReceiptDrawerState() throws Exception {
        var credential = UUID.randomUUID().toString();
        var gate =
                new InventorySecurity.IdentityFilter(
                        "test-gateway", "test-recipe", "test-order", credential);
        for (String supplied :
                new String[] {"test-gateway", "test-order", "test-recipe", credential}) {
            var req = request(supplied);
            req.setMethod("POST");
            req.setRequestURI("/internal/inventory/receipt-drawers");
            var response = new MockHttpServletResponse();
            gate.doFilter(
                    req,
                    response,
                    (q, r) -> {
                        assertThat(supplied).isEqualTo(credential);
                        assertThat(
                                        SecurityContextHolder.getContext()
                                                .getAuthentication()
                                                .getPrincipal())
                                .isEqualTo("receipt-drawers");
                    });
            assertThat(response.getStatus()).isEqualTo(supplied.equals(credential) ? 200 : 401);
            assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        }
        var duplicate = request(credential);
        duplicate.setRequestURI("/internal/inventory/receipt-drawers");
        duplicate.setMethod("POST");
        duplicate.addHeader("X-Internal-Secret", credential);
        var response = new MockHttpServletResponse();
        gate.doFilter(duplicate, response, (q, r) -> fail("Ambiguous credential"));
        assertThat(response.getStatus()).isEqualTo(401);
    }

    final InventorySecurity.IdentityFilter filter =
            new InventorySecurity.IdentityFilter("test-gateway", "test-recipe");

    MockHttpServletRequest request(String secret) {
        var q = new MockHttpServletRequest();
        q.addHeader("X-Internal-Secret", secret);
        q.addHeader("X-Tenant-Id", UUID.randomUUID().toString());
        q.addHeader("X-User-Id", UUID.randomUUID().toString());
        q.addHeader("X-User-Role", "OWNER");
        return q;
    }

    @Test
    void forgedHeadersWithoutSecretAreRejected() throws Exception {
        var r = new MockHttpServletResponse();
        filter.doFilter(request("wrong"), r, (q, s) -> fail("Must reject forged identity"));
        assertThat(r.getStatus()).isEqualTo(401);
    }

    @Test
    void tenantIsMandatory() throws Exception {
        var q = request("test-gateway");
        q.removeHeader("X-Tenant-Id");
        var r = new MockHttpServletResponse();
        filter.doFilter(q, r, (a, b) -> fail("Missing tenant"));
        assertThat(r.getStatus()).isEqualTo(401);
    }

    @Test
    void recipeCannotImpersonateOwnerAndContextIsCleared() throws Exception {
        filter.doFilter(
                request("test-recipe"),
                new MockHttpServletResponse(),
                (q, r) -> {
                    var p =
                            (InventoryIdentity)
                                    SecurityContextHolder.getContext()
                                            .getAuthentication()
                                            .getPrincipal();
                    assertThat(p.role()).isEqualTo("RECIPE");
                    assertThat(p.userId()).isNull();
                });
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }

    @Test
    void contextIsClearedAfterExceptionAndNextRequest() throws Exception {
        assertThatThrownBy(
                        () ->
                                filter.doFilter(
                                        request("test-gateway"),
                                        new MockHttpServletResponse(),
                                        (q, r) -> {
                                            throw new ServletException("test");
                                        }))
                .isInstanceOf(ServletException.class);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        var r = new MockHttpServletResponse();
        filter.doFilter(request("wrong"), r, (a, b) -> fail("Previous context leaked"));
        assertThat(r.getStatus()).isEqualTo(401);
    }
}
