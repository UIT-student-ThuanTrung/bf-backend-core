package com.bf.catalog.controller;

import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.OptionGroup;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductBranchSetting;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.entity.enums.UnavailableReason;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.common.exception.BadRequestException;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalSalesQuoteControllerTest {

    private final String secret = "test-secret";
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID variantId = UUID.randomUUID();
    private final UUID optionId = UUID.randomUUID();

    @Test
    void quoteReturnsExpectedPricingAndVat() throws Exception {
        var variantRepo = mock(ProductVariantRepository.class);
        var optionRepo = mock(OptionItemRepository.class);
        var branchSettingRepo = mock(ProductBranchSettingRepository.class);

        UUID productId = UUID.randomUUID();
        UUID categoryId = UUID.randomUUID();
        var category = Category.builder().id(categoryId).categoryName("Đồ uống").build();
        var product = Product.builder()
                .id(productId)
                .category(category)
                .productName("Trà sữa Tắc")
                .status(ProductStatus.ACTIVE)
                .vatRate(new BigDecimal("8.00"))
                .prepAreaId(UUID.randomUUID())
                .updatedAt(Instant.now())
                .build();

        var variant = ProductVariant.builder()
                .id(variantId)
                .product(product)
                .sizeName("Size L")
                .basePrice(new BigDecimal("45000"))
                .isActive(true)
                .build();

        var optionGroup = OptionGroup.builder().groupName("Topping").build();
        var optionItem = OptionItem.builder()
                .id(optionId)
                .optionGroup(optionGroup)
                .itemName("Trân châu trắng")
                .priceDelta(new BigDecimal("5000"))
                .isActive(true)
                .build();

        when(variantRepo.findByIdAndTenantId(variantId, tenantId)).thenReturn(Optional.of(variant));
        when(optionRepo.findByIdInAndTenantId(List.of(optionId), tenantId)).thenReturn(List.of(optionItem));
        when(branchSettingRepo.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId))
                .thenReturn(Optional.empty());

        var controller = new InternalSalesQuoteController(variantRepo, optionRepo, branchSettingRepo);
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        String body = String.format(
                "{\"variantId\":\"%s\",\"quantity\":2,\"optionItemIds\":[\"%s\"],\"note\":\"it da\"}",
                variantId, optionId
        );

        mvc.perform(post("/internal/catalog/sales-quote")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.variantId").value(variantId.toString()))
                .andExpect(jsonPath("$.data.productId").value(productId.toString()))
                .andExpect(jsonPath("$.data.categoryId").value(categoryId.toString()))
                .andExpect(jsonPath("$.data.productName").value("Trà sữa Tắc"))
                .andExpect(jsonPath("$.data.variantName").value("Size L"))
                .andExpect(jsonPath("$.data.unitPriceSnapshot").value(45000))
                .andExpect(jsonPath("$.data.vatRate").value(8))
                .andExpect(jsonPath("$.data.options[0].optionItemId").value(optionId.toString()))
                .andExpect(jsonPath("$.data.options[0].optionName").value("Trân châu trắng"))
                .andExpect(jsonPath("$.data.options[0].optionGroupName").value("Topping"))
                .andExpect(jsonPath("$.data.options[0].priceDeltaSnapshot").value(5000));
    }

    @Test
    void quoteRejectsProductMarkedOutOfStockForBranch() {
        var variantRepo = mock(ProductVariantRepository.class);
        var optionRepo = mock(OptionItemRepository.class);
        var branchSettingRepo = mock(ProductBranchSettingRepository.class);

        UUID productId = UUID.randomUUID();
        var product = Product.builder()
                .id(productId)
                .status(ProductStatus.ACTIVE)
                .vatRate(new BigDecimal("8.00"))
                .build();
        var variant = ProductVariant.builder()
                .id(variantId)
                .product(product)
                .basePrice(new BigDecimal("45000"))
                .isActive(true)
                .build();
        var outOfStockSetting = ProductBranchSetting.builder()
                .tenantId(tenantId)
                .branchId(branchId)
                .product(product)
                .isAvailable(false)
                .unavailableReason(UnavailableReason.OUT_OF_STOCK)
                .build();

        when(variantRepo.findByIdAndTenantId(variantId, tenantId)).thenReturn(Optional.of(variant));
        when(branchSettingRepo.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId))
                .thenReturn(Optional.of(outOfStockSetting));

        var controller = new InternalSalesQuoteController(variantRepo, optionRepo, branchSettingRepo);
        ReflectionTestUtils.setField(controller, "orderSecret", secret);

        assertThatThrownBy(() -> controller.getSalesQuote(
                secret, tenantId, branchId,
                new InternalSalesQuoteController.SalesQuoteRequest(variantId, 1, List.of(), null)
        )).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("out of stock");
    }
}
