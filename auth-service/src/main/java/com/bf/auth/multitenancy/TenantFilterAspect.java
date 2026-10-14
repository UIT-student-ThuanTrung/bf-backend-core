package com.bf.auth.multitenancy;

import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.persistence.EntityManager;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.hibernate.Session;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Aspect tự động kích hoạt hoặc vô hiệu hóa Hibernate Filter "tenantFilter"
 * trên Session hiện tại trước khi các phương thức Service / Repository được thực thi.
 */
@Aspect
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
@RequiredArgsConstructor
@Slf4j
public class TenantFilterAspect {

    public static final String FILTER_NAME = "tenantFilter";
    public static final String PARAM_TENANT_ID = "tenantId";

    private final EntityManager entityManager;

    @Before("execution(* com.bf.auth.service..*.*(..)) || " +
            "execution(* com.bf.auth.repository..*.*(..)) || " +
            "@within(org.springframework.transaction.annotation.Transactional) || " +
            "@annotation(org.springframework.transaction.annotation.Transactional)")
    public void applyTenantFilter() {
        Session session = getSession();
        if (session == null) {
            return;
        }

        if (TenantContextHolder.isSystemScope()) {
            if (session.getEnabledFilter(FILTER_NAME) != null) {
                session.disableFilter(FILTER_NAME);
                log.debug("System scope active: disabled Hibernate filter '{}'", FILTER_NAME);
            }
            return;
        }

        UUID tenantId = TenantContextHolder.getTenantId();
        if (tenantId != null) {
            session.enableFilter(FILTER_NAME).setParameter(PARAM_TENANT_ID, tenantId);
            log.debug("Enabled Hibernate filter '{}' with tenantId: {}", FILTER_NAME, tenantId);
        } else {
            if (session.getEnabledFilter(FILTER_NAME) != null) {
                session.disableFilter(FILTER_NAME);
                log.debug("No tenant in context: disabled Hibernate filter '{}'", FILTER_NAME);
            }
        }
    }

    private Session getSession() {
        try {
            return entityManager.unwrap(Session.class);
        } catch (Exception ex) {
            log.trace("Could not unwrap Hibernate Session from EntityManager: {}", ex.getMessage());
            return null;
        }
    }
}

