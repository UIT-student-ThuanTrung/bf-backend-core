package com.bf.catalog.repository;

import com.bf.catalog.entity.ProductOptionGroup;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
public interface ProductOptionGroupRepository extends JpaRepository<ProductOptionGroup, UUID> {
    List<ProductOptionGroup> findByTenantIdAndProductId(UUID tenantId, UUID productId);

    List<ProductOptionGroup> findByProductId(UUID productId);

    boolean existsByProductIdAndOptionGroupId(UUID productId, UUID optionGroupId);
}
