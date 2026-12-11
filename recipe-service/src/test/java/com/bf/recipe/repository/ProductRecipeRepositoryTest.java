package com.bf.recipe.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.multitenancy.TenantFilterAspect;
import com.bf.recipe.entity.ProductRecipe;

import jakarta.persistence.EntityManager;

import org.hibernate.Session;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@SpringBootTest
@Transactional
@DisplayName("Integration Test: ProductRecipeRepository & Multi-tenancy Mapping")
class ProductRecipeRepositoryTest {

    @Autowired private ProductRecipeRepository recipeRepository;

    @Autowired private EntityManager entityManager;

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        Session session = entityManager.unwrap(Session.class);
        if (session != null && session.getEnabledFilter(TenantFilterAspect.FILTER_NAME) != null) {
            session.disableFilter(TenantFilterAspect.FILTER_NAME);
        }
    }

    @Test
    @DisplayName("TC-01: Tự động gán tenantId qua TenantEntityListener khi persist ProductRecipe")
    void save_AutoPopulatesTenantId() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        ProductRecipe recipe =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(materialId)
                        .quantity(new BigDecimal("30.000"))
                        .unit("g")
                        .conversionFactor(new BigDecimal("1000.0000"))
                        .build();

        ProductRecipe saved = recipeRepository.saveAndFlush(recipe);
        entityManager.clear();

        ProductRecipe found = recipeRepository.findById(saved.getId()).orElseThrow();
        assertThat(found.getId()).isNotNull();
        assertThat(found.getTenantId()).isEqualTo(tenantId);
        assertThat(found.getCreatedAt()).isNotNull();
        assertThat(found.getUpdatedAt()).isNotNull();
        assertThat(found.getQuantity()).isEqualByComparingTo("30.000");
    }

    @Test
    @DisplayName("TC-02: Truy vấn danh sách nguyên liệu theo sellingProductId")
    void findBySellingProductId_ReturnsCorrectItems() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        UUID productId = UUID.randomUUID();
        UUID materialTea = UUID.randomUUID();
        UUID materialMilk = UUID.randomUUID();

        ProductRecipe recipeTea =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(materialTea)
                        .quantity(new BigDecimal("30.000"))
                        .unit("g")
                        .build();

        ProductRecipe recipeMilk =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(materialMilk)
                        .quantity(new BigDecimal("150.000"))
                        .unit("ml")
                        .build();

        recipeRepository.save(recipeTea);
        recipeRepository.save(recipeMilk);
        recipeRepository.flush();

        List<ProductRecipe> recipes = recipeRepository.findBySellingProductId(productId);

        assertThat(recipes).hasSize(2);
        assertThat(recipes)
                .extracting(ProductRecipe::getRawMaterialId)
                .containsExactlyInAnyOrder(materialTea, materialMilk);
    }

    @Test
    @DisplayName(
            "TC-03: Kiểm tra nguyên liệu đã tồn tại trong công thức món"
                    + " (existsBySellingProductIdAndRawMaterialId)")
    void existsBySellingProductIdAndRawMaterialId_ReturnsTrueWhenExists() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        ProductRecipe recipe =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(materialId)
                        .quantity(new BigDecimal("4.000"))
                        .unit("quả")
                        .build();

        recipeRepository.saveAndFlush(recipe);

        boolean exists =
                recipeRepository.existsBySellingProductIdAndRawMaterialId(productId, materialId);
        boolean notExists =
                recipeRepository.existsBySellingProductIdAndRawMaterialId(
                        productId, UUID.randomUUID());

        assertThat(exists).isTrue();
        assertThat(notExists).isFalse();
    }

    @Test
    @DisplayName("TC-04: Xóa toàn bộ công thức cũ của món theo sellingProductId")
    void deleteBySellingProductId_RemovesAllItemsForProduct() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        UUID productId = UUID.randomUUID();

        ProductRecipe recipe1 =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(UUID.randomUUID())
                        .quantity(new BigDecimal("10.000"))
                        .unit("g")
                        .build();

        ProductRecipe recipe2 =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(UUID.randomUUID())
                        .quantity(new BigDecimal("20.000"))
                        .unit("g")
                        .build();

        recipeRepository.save(recipe1);
        recipeRepository.save(recipe2);
        recipeRepository.flush();

        recipeRepository.deleteBySellingProductId(productId);
        recipeRepository.flush();

        List<ProductRecipe> afterDelete = recipeRepository.findBySellingProductId(productId);
        assertThat(afterDelete).isEmpty();
    }

    @Test
    @DisplayName(
            "TC-05: Vi phạm ràng buộc duy nhất (uk_recipe_tenant_product_material) khi trùng món và"
                    + " nguyên liệu trong cùng tenant")
    void duplicateRecipeItem_ThrowsDataIntegrityViolationException() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        ProductRecipe recipe1 =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(materialId)
                        .quantity(new BigDecimal("30.000"))
                        .unit("g")
                        .build();

        ProductRecipe recipe2 =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(materialId)
                        .quantity(new BigDecimal("40.000"))
                        .unit("g")
                        .build();

        recipeRepository.saveAndFlush(recipe1);

        assertThatThrownBy(
                        () -> {
                            recipeRepository.saveAndFlush(recipe2);
                        })
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    @DisplayName("TC-06: Cô lập dữ liệu giữa 2 tenant bằng Hibernate Filter")
    void hibernateFilter_IsolatesDataBetweenTenants() {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID productId = UUID.randomUUID();

        // Seed tenant A
        ProductRecipe recipeA =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(UUID.randomUUID())
                        .quantity(new BigDecimal("25.000"))
                        .unit("g")
                        .build();
        recipeA.setTenantId(tenantA);
        recipeRepository.save(recipeA);

        // Seed tenant B
        ProductRecipe recipeB =
                ProductRecipe.builder()
                        .sellingProductId(productId)
                        .rawMaterialId(UUID.randomUUID())
                        .quantity(new BigDecimal("35.000"))
                        .unit("g")
                        .build();
        recipeB.setTenantId(tenantB);
        recipeRepository.save(recipeB);

        recipeRepository.flush();
        entityManager.clear();

        // Filter tenant A
        TenantContextHolder.setTenantId(tenantA);
        Session session = entityManager.unwrap(Session.class);
        session.enableFilter(TenantFilterAspect.FILTER_NAME)
                .setParameter(TenantFilterAspect.PARAM_TENANT_ID, tenantA);

        List<ProductRecipe> recipesForTenantA = recipeRepository.findAll();
        assertThat(recipesForTenantA).hasSize(1);
        assertThat(recipesForTenantA.get(0).getTenantId()).isEqualTo(tenantA);
        assertThat(recipesForTenantA.get(0).getQuantity()).isEqualByComparingTo("25.000");

        // Filter tenant B
        TenantContextHolder.setTenantId(tenantB);
        session.enableFilter(TenantFilterAspect.FILTER_NAME)
                .setParameter(TenantFilterAspect.PARAM_TENANT_ID, tenantB);
        List<ProductRecipe> recipesForTenantB = recipeRepository.findAll();
        assertThat(recipesForTenantB).hasSize(1);
        assertThat(recipesForTenantB.get(0).getTenantId()).isEqualTo(tenantB);
        assertThat(recipesForTenantB.get(0).getQuantity()).isEqualByComparingTo("35.000");
    }
}
