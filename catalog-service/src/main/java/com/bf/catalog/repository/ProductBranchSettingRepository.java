package com.bf.catalog.repository;

import com.bf.catalog.entity.ProductBranchSetting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProductBranchSettingRepository extends JpaRepository<ProductBranchSetting, UUID> {

    Optional<ProductBranchSetting> findByTenantIdAndBranchIdAndProductId(UUID tenantId, UUID branchId, UUID productId);

    List<ProductBranchSetting> findByTenantIdAndBranchId(UUID tenantId, UUID branchId);

    List<ProductBranchSetting> findByTenantIdAndBranchIdAndProductIdIn(UUID tenantId, UUID branchId, Collection<UUID> productIds);

    List<ProductBranchSetting> findByTenantIdAndBranchIdAndIsAvailableFalse(UUID tenantId, UUID branchId);

    List<ProductBranchSetting> findByIsAvailableFalseAndAvailableAgainAtBefore(Instant time);
}
