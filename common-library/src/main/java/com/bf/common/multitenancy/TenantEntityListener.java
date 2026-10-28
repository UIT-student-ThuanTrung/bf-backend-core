package com.bf.common.multitenancy;

import jakarta.persistence.PrePersist;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

/**
 * JPA EntityListener tự động gán tenantId và branchId từ TenantContextHolder vào BaseTenantEntity / BaseBranchEntity khi persist.
 */
public class TenantEntityListener {

    private static final Logger log = LoggerFactory.getLogger(TenantEntityListener.class);

    @PrePersist
    public void prePersist(BaseTenantEntity entity) {
        if (entity.getTenantId() == null) {
            UUID tenantId = TenantContextHolder.getTenantId();
            if (tenantId != null) {
                entity.setTenantId(tenantId);
                log.debug("Auto-populated tenantId '{}' on entity {}", tenantId, entity.getClass().getSimpleName());
            }
        }

        if (entity instanceof BaseBranchEntity branchEntity && branchEntity.getBranchId() == null) {
            UUID branchId = TenantContextHolder.getBranchId();
            if (branchId != null) {
                branchEntity.setBranchId(branchId);
                log.debug("Auto-populated branchId '{}' on entity {}", branchId, entity.getClass().getSimpleName());
            }
        }
    }
}
