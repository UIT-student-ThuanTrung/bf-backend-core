package com.bf.catalog.repository;

import com.bf.catalog.entity.Product;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface ProductRepository extends JpaRepository<Product, UUID>, JpaSpecificationExecutor<Product> {

    Optional<Product> findByIdAndTenantId(UUID id, UUID tenantId);

    List<Product> findByTenantIdAndIdIn(UUID tenantId, Collection<UUID> ids);

    List<Product> findByTenantIdAndCategoryIdIn(UUID tenantId, Collection<UUID> categoryIds);

    boolean existsByTenantIdAndProductCodeIgnoreCase(UUID tenantId, String productCode);

    boolean existsByTenantIdAndProductCodeIgnoreCaseAndIdNot(UUID tenantId, String productCode, UUID id);

    long countByTenantIdAndCategoryId(UUID tenantId, UUID categoryId);
}
