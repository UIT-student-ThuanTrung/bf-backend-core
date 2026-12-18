package com.bf.catalog.repository;

import com.bf.catalog.entity.ProductAvailabilityLog;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
@Transactional
public interface ProductAvailabilityLogRepository extends JpaRepository<ProductAvailabilityLog, UUID> {

    List<ProductAvailabilityLog> findByTenantIdAndBranchIdAndProductIdOrderByCreatedAtDesc(
            UUID tenantId, UUID branchId, UUID productId);

    List<ProductAvailabilityLog> findByTenantIdAndProductIdOrderByCreatedAtDesc(
            UUID tenantId, UUID productId);
}
