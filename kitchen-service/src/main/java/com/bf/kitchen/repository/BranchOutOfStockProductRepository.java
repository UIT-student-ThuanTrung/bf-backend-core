package com.bf.kitchen.repository;

import com.bf.kitchen.entity.BranchOutOfStockProduct;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface BranchOutOfStockProductRepository extends JpaRepository<BranchOutOfStockProduct, BranchOutOfStockProduct.BranchProductId> {
    List<BranchOutOfStockProduct> findByTenantIdAndBranchId(UUID tenantId, UUID branchId);
    Optional<BranchOutOfStockProduct> findByTenantIdAndBranchIdAndProductId(UUID tenantId, UUID branchId, UUID productId);
    void deleteByTenantIdAndBranchIdAndProductId(UUID tenantId, UUID branchId, UUID productId);
}
