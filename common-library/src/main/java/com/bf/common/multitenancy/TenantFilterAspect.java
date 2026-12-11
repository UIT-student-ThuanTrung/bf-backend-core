package com.bf.common.multitenancy;

import jakarta.persistence.EntityManager;

import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.annotation.Before;
import org.hibernate.Session;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;

import java.util.UUID;

/**
 * Aspect tự động kích hoạt hoặc vô hiệu hóa Hibernate Filter "tenantFilter" trên Session hiện tại
 * trước khi các phương thức Service / Repository được thực thi. Áp dụng thống nhất cho toàn bộ các
 * package com.bf..service và com.bf..repository.
 */
@Aspect
@Order(Ordered.LOWEST_PRECEDENCE)
public class TenantFilterAspect {

    private static final Logger log = LoggerFactory.getLogger(TenantFilterAspect.class);

    public static final String FILTER_NAME = "tenantFilter";
    public static final String PARAM_TENANT_ID = "tenantId";

    private final EntityManager entityManager;

    public TenantFilterAspect(EntityManager entityManager) {
        this.entityManager = entityManager;
    }

    // AspectJ type patterns are strings; Java imports cannot resolve these names.
    @SuppressWarnings("checkstyle:NoInlineFqcn")
    @Before(
            "execution(* com.bf..service..*.*(..)) || "
                    + "execution(* com.bf..repository..*.*(..)) || "
                    + "this(org.springframework.data.repository.Repository) || "
                    + "@within(org.springframework.transaction.annotation.Transactional) || "
                    + "@annotation(org.springframework.transaction.annotation.Transactional)")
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
