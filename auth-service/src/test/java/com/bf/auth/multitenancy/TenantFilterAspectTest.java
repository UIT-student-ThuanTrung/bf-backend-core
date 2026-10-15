package com.bf.auth.multitenancy;

import com.bf.common.multitenancy.TenantFilterAspect;
import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.persistence.EntityManager;
import org.hibernate.Filter;
import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.UUID;

import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: TenantFilterAspect Session Filter Activation")
class TenantFilterAspectTest {

    @Mock
    private EntityManager entityManager;

    @Mock
    private Session session;

    @Mock
    private Filter filter;

    private TenantFilterAspect aspect;

    @BeforeEach
    void setUp() {
        aspect = new TenantFilterAspect(entityManager);
        when(entityManager.unwrap(Session.class)).thenReturn(session);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("TC-01: Khi có tenantId trong context, aspect tự động enableFilter và setParameter")
    void applyTenantFilter_WithTenantId_EnablesFilter() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        when(session.enableFilter("tenantFilter")).thenReturn(filter);

        aspect.applyTenantFilter();

        verify(session).enableFilter("tenantFilter");
        verify(filter).setParameter("tenantId", tenantId);
    }

    @Test
    @DisplayName("TC-02: Khi có cờ systemScope, aspect tự động disableFilter để truy cập toàn hệ thống")
    void applyTenantFilter_WithSystemScope_DisablesFilter() {
        TenantContextHolder.setSystemScope(true);
        when(session.getEnabledFilter("tenantFilter")).thenReturn(filter);

        aspect.applyTenantFilter();

        verify(session).disableFilter("tenantFilter");
        verify(session, never()).enableFilter(anyString());
    }

    @Test
    @DisplayName("TC-03: Khi không có tenantId và không có systemScope, aspect vô hiệu hóa filter nếu đang mở")
    void applyTenantFilter_WithoutTenantId_DisablesFilter() {
        TenantContextHolder.clear();
        when(session.getEnabledFilter("tenantFilter")).thenReturn(filter);

        aspect.applyTenantFilter();

        verify(session).disableFilter("tenantFilter");
    }
}

