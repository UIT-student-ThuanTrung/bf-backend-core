package com.bf.recipe.multitenancy;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.recipe.entity.BaseTenantEntity;
import jakarta.persistence.PrePersist;
import lombok.extern.slf4j.Slf4j;

import java.util.UUID;

/**
 * JPA EntityListener tự động gán tenantId từ TenantContextHolder vào BaseTenantEntity khi persist.
 */
@Slf4j
public class TenantEntityListener {

    @PrePersist
    public void prePersist(BaseTenantEntity entity) {
        if (entity.getTenantId() == null) {
            UUID tenantId = TenantContextHolder.getTenantId();
            if (tenantId != null) {
                entity.setTenantId(tenantId);
                log.debug("Auto-populated tenantId '{}' on entity {}", tenantId, entity.getClass().getSimpleName());
            }
        }
    }
}

