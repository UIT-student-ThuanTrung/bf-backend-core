package com.bf.catalog.repository;

import com.bf.catalog.entity.ProductOptionGroup;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Repository
@Transactional
public interface ProductOptionGroupRepository extends JpaRepository<ProductOptionGroup, UUID> {
    @Query(
            "select link from ProductOptionGroup link join fetch link.optionGroup optionGroup "
                    + "where link.tenantId = :tenantId and link.product.id = :productId "
                    + "and optionGroup.tenantId = :tenantId")
    List<ProductOptionGroup> findScopedOwnerGroups(
            @Param("tenantId") UUID tenantId, @Param("productId") UUID productId);

    List<ProductOptionGroup> findByTenantIdAndProductId(UUID tenantId, UUID productId);

    List<ProductOptionGroup> findByProductId(UUID productId);

    boolean existsByProductIdAndOptionGroupId(UUID productId, UUID optionGroupId);
}
