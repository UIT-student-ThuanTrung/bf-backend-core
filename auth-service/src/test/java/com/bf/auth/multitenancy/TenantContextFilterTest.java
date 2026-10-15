package com.bf.auth.multitenancy;

import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Unit Test: TenantContextFilter HTTP Header Processing")
class TenantContextFilterTest {

    private final TenantContextFilter filter = new TenantContextFilter();

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("TC-01: Header X-Tenant-Id hợp lệ được bind vào TenantContextHolder và clear sau khi hoàn tất request")
    void doFilter_ValidTenantHeader_SetsAndClearsContext() throws ServletException, IOException {
        UUID expectedTenantId = UUID.randomUUID();
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TenantContextFilter.TENANT_HEADER, expectedTenantId.toString());
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<UUID> capturedTenantId = new AtomicReference<>();
        FilterChain chain = (req, res) -> capturedTenantId.set(TenantContextHolder.getTenantId());

        filter.doFilter(request, response, chain);

        assertThat(capturedTenantId.get()).isEqualTo(expectedTenantId);
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
    }

    @Test
    @DisplayName("TC-02: Header X-Tenant-Id không đúng định dạng UUID trả về 400 Bad Request và không gọi chain tiếp theo")
    void doFilter_InvalidTenantHeader_Returns400() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        request.addHeader(TenantContextFilter.TENANT_HEADER, "invalid-not-a-uuid");
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<Boolean> chainCalled = new AtomicReference<>(false);
        FilterChain chain = (req, res) -> chainCalled.set(true);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_BAD_REQUEST);
        assertThat(chainCalled.get()).isFalse();
        assertThat(TenantContextHolder.getTenantId()).isNull();
    }

    @Test
    @DisplayName("TC-03: Không có header X-Tenant-Id thì request vẫn tiếp tục với TenantContextHolder null và clear trong finally")
    void doFilter_NoTenantHeader_ProceedsWithNullContext() throws ServletException, IOException {
        MockHttpServletRequest request = new MockHttpServletRequest();
        MockHttpServletResponse response = new MockHttpServletResponse();

        AtomicReference<UUID> capturedTenantId = new AtomicReference<>(UUID.randomUUID());
        FilterChain chain = (req, res) -> capturedTenantId.set(TenantContextHolder.getTenantId());

        filter.doFilter(request, response, chain);

        assertThat(capturedTenantId.get()).isNull();
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(response.getStatus()).isEqualTo(HttpServletResponse.SC_OK);
    }
}

