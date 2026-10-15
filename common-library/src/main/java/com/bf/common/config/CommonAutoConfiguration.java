package com.bf.common.config;

import com.bf.common.filter.MdcCorrelationIdFilter;
import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantFilterAspect;
import jakarta.persistence.EntityManager;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Tự động đăng ký các Bean hạ tầng dùng chung (MDC Filter, Tenant Filter, Hibernate Aspect)
 * cho bất kỳ Spring Boot service nào phụ thuộc vào common-library.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CommonAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public MdcCorrelationIdFilter mdcCorrelationIdFilter() {
        return new MdcCorrelationIdFilter();
    }

    @Bean
    @ConditionalOnMissingBean
    public TenantContextFilter tenantContextFilter() {
        return new TenantContextFilter();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(EntityManager.class)
    public static class JpaMultitenancyConfiguration {

        @Bean
        @ConditionalOnMissingBean
        public TenantFilterAspect tenantFilterAspect(EntityManager entityManager) {
            return new TenantFilterAspect(entityManager);
        }
    }
}
