package com.bf.recipe.multitenancy;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.multitenancy.TenantEntityListener;
import com.bf.recipe.entity.ProductRecipe;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Unit Test: Recipe TenantEntityListener PrePersist Hook")
class TenantEntityListenerTest {

    private final TenantEntityListener listener = new TenantEntityListener();

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("TC-01: Tự động gán tenantId từ TenantContext khi entity chưa có tenantId")
    void prePersist_PopulatesTenantIdFromContext() {
        UUID tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        ProductRecipe recipe = ProductRecipe.builder()
                .sellingProductId(UUID.randomUUID())
                .rawMaterialId(UUID.randomUUID())
                .quantity(new BigDecimal("30.000"))
                .unit("g")
                .build();

        listener.prePersist(recipe);

        assertThat(recipe.getTenantId()).isEqualTo(tenantId);
    }

    @Test
    @DisplayName("TC-02: Không ghi đè tenantId nếu entity đã được gán sẵn tenantId tường minh")
    void prePersist_DoesNotOverwriteExistingTenantId() {
        UUID existingTenantId = UUID.randomUUID();
        UUID contextTenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(contextTenantId);

        ProductRecipe recipe = ProductRecipe.builder()
                .sellingProductId(UUID.randomUUID())
                .rawMaterialId(UUID.randomUUID())
                .quantity(new BigDecimal("150.000"))
                .unit("ml")
                .build();
        recipe.setTenantId(existingTenantId);

        listener.prePersist(recipe);

        assertThat(recipe.getTenantId()).isEqualTo(existingTenantId);
    }

    @Test
    @DisplayName("TC-03: Không làm gì nếu TenantContext không có tenantId")
    void prePersist_WhenNoTenantInContext_RemainsNull() {
        TenantContextHolder.clear();

        ProductRecipe recipe = ProductRecipe.builder()
                .sellingProductId(UUID.randomUUID())
                .rawMaterialId(UUID.randomUUID())
                .quantity(new BigDecimal("4.000"))
                .unit("quả")
                .build();

        listener.prePersist(recipe);

        assertThat(recipe.getTenantId()).isNull();
    }
}

