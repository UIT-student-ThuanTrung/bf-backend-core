package com.bf.inventory.security;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class InventorySecurityTest {
    final InventorySecurity.IdentityFilter filter=new InventorySecurity.IdentityFilter("test-gateway","test-recipe");
    MockHttpServletRequest request(String secret) {
        var q=new MockHttpServletRequest();q.addHeader("X-Internal-Secret",secret);q.addHeader("X-Tenant-Id",UUID.randomUUID().toString());
        q.addHeader("X-User-Id",UUID.randomUUID().toString());q.addHeader("X-User-Role","OWNER");return q;
    }
    @Test void forgedHeadersWithoutSecretAreRejected() throws Exception {
        var r=new MockHttpServletResponse();filter.doFilter(request("wrong"),r,(q,s)->fail("Must reject forged identity"));assertThat(r.getStatus()).isEqualTo(401);
    }
    @Test void tenantIsMandatory() throws Exception {
        var q=request("test-gateway");q.removeHeader("X-Tenant-Id");var r=new MockHttpServletResponse();
        filter.doFilter(q,r,(a,b)->fail("Missing tenant"));assertThat(r.getStatus()).isEqualTo(401);
    }
    @Test void recipeCannotImpersonateOwnerAndContextIsCleared() throws Exception {
        filter.doFilter(request("test-recipe"),new MockHttpServletResponse(),(q,r)->{
            var p=(InventoryIdentity)SecurityContextHolder.getContext().getAuthentication().getPrincipal();assertThat(p.role()).isEqualTo("RECIPE");assertThat(p.userId()).isNull();
        });assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    }
    @Test void contextIsClearedAfterExceptionAndNextRequest() throws Exception {
        assertThatThrownBy(()->filter.doFilter(request("test-gateway"),new MockHttpServletResponse(),(q,r)->{ throw new jakarta.servlet.ServletException("test"); })).isInstanceOf(jakarta.servlet.ServletException.class);
        assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
        var r=new MockHttpServletResponse();filter.doFilter(request("wrong"),r,(a,b)->fail("Previous context leaked"));assertThat(r.getStatus()).isEqualTo(401);
    }
}
