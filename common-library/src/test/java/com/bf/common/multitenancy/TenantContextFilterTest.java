package com.bf.common.multitenancy;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import java.io.IOException;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class TenantContextFilterTest {
    private final TenantContextFilter filter = new TenantContextFilter();
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();

    @AfterEach
    void cleanup() {
        TenantContextHolder.clear(); // Assertions below run before teardown, including on the worker.
    }

    private MockHttpServletRequest request(String tenantValue, String branchValue) {
        MockHttpServletRequest request = new MockHttpServletRequest();
        if (tenantValue != null) {
            request.addHeader(TenantContextFilter.TENANT_HEADER, tenantValue);
        }
        if (branchValue != null) {
            request.addHeader(TenantContextFilter.BRANCH_HEADER, branchValue);
        }
        return request;
    }

    private void assertClean() {
        assertThat(TenantContextHolder.getTenantId()).isNull();
        assertThat(TenantContextHolder.getBranchId()).isNull();
        assertThat(TenantContextHolder.isSystemScope()).isFalse();
    }

    @Test
    void validTenantAndInvalidBranchMustClearBeforeReturning400() throws Exception {
        AtomicBoolean called = new AtomicBoolean();
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request(tenant.toString(), "invalid-branch"), response,
                (req, res) -> called.set(true));
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getErrorMessage()).isEqualTo("Invalid X-Branch-Id format. Must be a valid UUID.");
        assertThat(called).isFalse();
        assertClean();
    }

    @Test
    void validAndTrimmedHeadersAreAvailableUntilTheChainReturns() throws Exception {
        AtomicBoolean called = new AtomicBoolean();
        filter.doFilter(request(" " + tenant + " ", " " + branch + " "), new MockHttpServletResponse(),
                (req, res) -> {
                    called.set(true);
                    assertThat(TenantContextHolder.getTenantId()).isEqualTo(tenant);
                    assertThat(TenantContextHolder.getBranchId()).isEqualTo(branch);
                    TenantContextHolder.setSystemScope(true);
                });
        assertThat(called).isTrue();
        assertClean();
    }

    @Test
    void missingBlankAndPartialHeadersKeepExistingSemantics() throws Exception {
        for (String[] headers : new String[][]{{null, null}, {" ", ""}, {tenant.toString(), null}, {null, branch.toString()}}) {
            AtomicBoolean called = new AtomicBoolean();
            filter.doFilter(request(headers[0], headers[1]), new MockHttpServletResponse(), (req, res) -> {
                called.set(true);
                assertThat(TenantContextHolder.getTenantId()).isEqualTo(
                        headers[0] != null && !headers[0].isBlank() ? tenant : null);
                assertThat(TenantContextHolder.getBranchId()).isEqualTo(headers[1] != null && !headers[1].isBlank() ? branch : null);
            });
            assertThat(called).isTrue();
            assertClean();
        }
    }

    @Test
    void invalidTenantClearsPreexistingContextWithoutCallingTheChain() throws Exception {
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(branch);
        TenantContextHolder.setSystemScope(true);
        AtomicBoolean called = new AtomicBoolean();
        MockHttpServletResponse response = new MockHttpServletResponse();
        filter.doFilter(request("bad-tenant", branch.toString()), response, (req, res) -> called.set(true));
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getErrorMessage()).isEqualTo("Invalid X-Tenant-Id format. Must be a valid UUID.");
        assertThat(called).isFalse();
        assertClean();
    }

    @Test
    void sendErrorFailureStillClearsAndPropagates() throws Exception {
        HttpServletResponse response = mock(HttpServletResponse.class);
        IOException failure = new IOException("test sendError failure");
        doThrow(failure).when(response).sendError(anyInt(), anyString());
        assertThatThrownBy(() -> filter.doFilter(request(tenant.toString(), "bad-branch"), response,
                (req, res) -> { throw new AssertionError("chain must not run"); })).isSameAs(failure);
        assertClean();
    }

    @Test
    void headerReadFailureStillClearsAndPropagates() {
        TenantContextHolder.setTenantId(tenant);
        TenantContextHolder.setBranchId(branch);
        TenantContextHolder.setSystemScope(true);
        HttpServletRequest request = mock(HttpServletRequest.class);
        when(request.getDispatcherType()).thenReturn(DispatcherType.REQUEST);
        IllegalStateException failure = new IllegalStateException("test header failure");
        when(request.getHeader(TenantContextFilter.TENANT_HEADER)).thenThrow(failure);
        assertThatThrownBy(() -> filter.doFilter(request, new MockHttpServletResponse(),
                (req, res) -> { throw new AssertionError("chain must not run"); })).isSameAs(failure);
        assertClean();
    }

    @Test
    void checkedAndRuntimeChainFailuresClearAllContextAndPropagateUnchanged() {
        for (Exception failure : new Exception[]{new ServletException("test servlet failure"),
                new IOException("test IO failure"), new IllegalArgumentException("test runtime failure")}) {
            FilterChain chain = (req, res) -> {
                TenantContextHolder.setSystemScope(true);
                if (failure instanceof ServletException servlet) {
                    throw servlet;
                }
                if (failure instanceof IOException io) {
                    throw io;
                }
                throw (RuntimeException) failure;
            };
            assertThatThrownBy(() -> filter.doFilter(request(tenant.toString(), branch.toString()),
                    new MockHttpServletResponse(), chain)).isSameAs(failure);
            assertClean();
        }
    }

    @Test
    void reusedWorkerNeverCarriesScopeFromRejectedRequestToTheNextRequest() throws Exception {
        try (var worker = Executors.newSingleThreadExecutor()) {
            worker.submit(() -> {
                try {
                    long thread = Thread.currentThread().threadId();
                    filter.doFilter(request(tenant.toString(), "bad-branch"), new MockHttpServletResponse(),
                            (req, res) -> { throw new AssertionError("chain must not run"); });
                    assertClean();
                    filter.doFilter(request(null, null), new MockHttpServletResponse(), (req, res) -> {
                        assertThat(Thread.currentThread().threadId()).isEqualTo(thread);
                        assertClean();
                    });
                    filter.doFilter(request(tenant.toString(), branch.toString()), new MockHttpServletResponse(),
                            (req, res) -> {
                                assertThat(Thread.currentThread().threadId()).isEqualTo(thread);
                                assertThat(TenantContextHolder.getTenantId()).isEqualTo(tenant);
                                assertThat(TenantContextHolder.getBranchId()).isEqualTo(branch);
                            });
                    assertClean();
                } finally {
                    TenantContextHolder.clear();
                }
                return null;
            }).get(10, TimeUnit.SECONDS);
        }
    }
}
