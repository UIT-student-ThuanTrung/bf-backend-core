package com.bf.catalog.repository;

import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.enums.ProductStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface ProductRepository extends JpaRepository<Product, UUID>, JpaSpecificationExecutor<Product> {

    Optional<Product> findByIdAndTenantId(UUID id, UUID tenantId);

    List<Product> findAllByTenantId(UUID tenantId);

    List<Product> findAllByTenantIdAndCategoryId(UUID tenantId, UUID categoryId);

    List<Product> findAllByTenantIdAndIsTopping(UUID tenantId, boolean isTopping);

    List<Product> findAllByTenantIdAndStatus(UUID tenantId, ProductStatus status);

    List<Product> findAllByTenantIdAndCategoryIdAndStatus(UUID tenantId, UUID categoryId, ProductStatus status);

    List<Product> findByTenantIdAndIdIn(UUID tenantId, Collection<UUID> ids);

    boolean existsByTenantIdAndProductCodeIgnoreCase(UUID tenantId, String productCode);

    boolean existsByTenantIdAndProductCodeIgnoreCaseAndIdNot(UUID tenantId, String productCode, UUID id);

    long countByTenantIdAndCategoryId(UUID tenantId, UUID categoryId);
}
