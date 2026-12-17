package com.bf.catalog.repository;

import com.bf.catalog.entity.ProductBranchSetting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import java.math.BigDecimal;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface ProductBranchSettingRepository extends JpaRepository<ProductBranchSetting, UUID> {

    @Transactional(propagation = Propagation.SUPPORTS)
    @Query(value = "select * from catalog_quote_setting(:tenant,:branch,:product)", nativeQuery = true)
    Optional<ProductBranchSetting> quoteSetting(UUID tenant, UUID branch, UUID product);

    @Transactional(propagation = Propagation.SUPPORTS)
    Optional<ProductBranchSetting> findByTenantIdAndBranchIdAndProductId(UUID tenantId, UUID branchId, UUID productId);

    List<ProductBranchSetting> findByTenantIdAndBranchId(UUID tenantId, UUID branchId);

    List<ProductBranchSetting> findByTenantIdAndBranchIdAndProductIdIn(UUID tenantId, UUID branchId, Collection<UUID> productIds);

    List<ProductBranchSetting> findByTenantIdAndBranchIdAndIsAvailableFalse(UUID tenantId, UUID branchId);

    List<ProductBranchSetting> findByIsAvailableFalseAndAvailableAgainAtBefore(Instant time);

    @Modifying(clearAutomatically = true)
    @Query(value = """
            INSERT INTO product_branch_settings (tenant_id, branch_id, product_id, menu_available, menu_price)
            VALUES (:tenant, :branch, :product, :available, :price)
            ON CONFLICT (tenant_id, branch_id, product_id) DO UPDATE
            SET menu_available = EXCLUDED.menu_available, menu_price = EXCLUDED.menu_price,
                updated_at = CURRENT_TIMESTAMP
            """, nativeQuery = true)
    void saveMenuOverride(UUID tenant, UUID branch, UUID product, Boolean available, BigDecimal price);
}
