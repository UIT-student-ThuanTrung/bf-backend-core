package com.bf.catalog.repository;

import com.bf.catalog.entity.ProductVariant;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface ProductVariantRepository extends JpaRepository<ProductVariant, UUID> {
    Optional<ProductVariant> findByIdAndTenantId(UUID id, UUID tenantId);

    List<ProductVariant> findByProductId(UUID productId);

    List<ProductVariant> findByProductIdOrderBySortOrderAsc(UUID productId);

    List<ProductVariant> findByProductIdInOrderBySortOrderAsc(List<UUID> productIds);

    Optional<ProductVariant> findByProductIdAndSizeCode(UUID productId, String sizeCode);

    boolean existsByProductIdAndSizeCode(UUID productId, String sizeCode);

    void deleteAllByProductId(UUID productId);
}
