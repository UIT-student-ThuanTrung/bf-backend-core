package com.bf.catalog.scheduler;

import com.bf.catalog.service.ProductService;
import com.bf.common.multitenancy.TenantContextHolder;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class BranchProductAvailabilityScheduler {

    private final ProductService productService;

    private final JdbcTemplate jdbc;

    @Scheduled(cron = "${catalog.availability.auto-resume-cron:0 */5 * * * *}")
    public void scanAndAutoResumeExpiredDishes() {
        if (TenantContextHolder.getTenantId() != null || TenantContextHolder.isSystemScope()) {
            throw new IllegalStateException("Unexpected scheduler scope");
        }
        for (UUID tenant : jdbc.queryForList("select * from catalog_due_tenants()", UUID.class)) {
            try {
                TenantContextHolder.setTenantId(tenant);
                productService.autoResumeExpiredSettings();
            } catch (RuntimeException failure) {
                log.error("Unable to resume expired settings for tenant={}", tenant, failure);
            } finally {
                TenantContextHolder.clear();
            }
        }
    }
}
