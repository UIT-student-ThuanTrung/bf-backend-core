package com.bf.common.config;

import com.bf.common.filter.MdcCorrelationIdFilter;
import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.common.multitenancy.TenantFilterAspect;
import com.bf.common.security.CommonSecurityConfig;
import com.bf.common.security.InternalAuthFilter;
import com.bf.common.security.JwtDirectAuthenticator;
import jakarta.persistence.EntityManager;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Import;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Tự động đăng ký các Bean hạ tầng dùng chung (MDC Filter, Tenant Filter, Hibernate Aspect, Security Filter)
 * cho bất kỳ Spring Boot service nào phụ thuộc vào common-library.
 */
@AutoConfiguration
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
public class CommonAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(name = "mdcCorrelationIdFilter")
    public MdcCorrelationIdFilter mdcCorrelationIdFilter() {
        return new MdcCorrelationIdFilter();
    }

    @Bean
    @ConditionalOnMissingBean(name = "tenantContextFilter")
    public TenantContextFilter tenantContextFilter() {
        return new TenantContextFilter();
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(EntityManager.class)
    public static class JpaMultitenancyConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "tenantFilterAspect")
        public TenantFilterAspect tenantFilterAspect(EntityManager entityManager) {
            return new TenantFilterAspect(entityManager);
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(SecurityFilterChain.class)
    @Import(CommonSecurityConfig.class)
    public static class SecurityInfrastructureConfiguration {

        @Bean
        @ConditionalOnMissingBean(name = "internalAuthFilter")
        public InternalAuthFilter internalAuthFilter(
                @Autowired(required = false) JwtDirectAuthenticator jwtDirectAuthenticator,
                @Value("${security.internal.secret-key:${INTERNAL_GATEWAY_SECRET:bf-internal-secret-token-2026}}") String expectedSecretKey) {
            return new InternalAuthFilter(jwtDirectAuthenticator, expectedSecretKey);
        }
    }
}
