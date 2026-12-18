package com.bf.recipe.repository;

import com.bf.recipe.entity.ProductRecipe;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface ProductRecipeRepository extends JpaRepository<ProductRecipe, UUID> {

    List<ProductRecipe> findBySellingProductId(UUID sellingProductId);

    List<ProductRecipe> findByTenantIdAndSellingProductId(UUID tenantId, UUID sellingProductId);

    Optional<ProductRecipe> findBySellingProductIdAndRawMaterialId(UUID sellingProductId, UUID rawMaterialId);

    Optional<ProductRecipe> findByTenantIdAndSellingProductIdAndRawMaterialId(UUID tenantId, UUID sellingProductId, UUID rawMaterialId);

    boolean existsBySellingProductIdAndRawMaterialId(UUID sellingProductId, UUID rawMaterialId);

    boolean existsByTenantIdAndSellingProductIdAndRawMaterialId(UUID tenantId, UUID sellingProductId, UUID rawMaterialId);

    long deleteBySellingProductId(UUID sellingProductId);

    void deleteByTenantIdAndSellingProductId(UUID tenantId, UUID sellingProductId);

    List<ProductRecipe> findByRawMaterialId(UUID rawMaterialId);

    List<ProductRecipe> findByTenantIdAndRawMaterialId(UUID tenantId, UUID rawMaterialId);
}

