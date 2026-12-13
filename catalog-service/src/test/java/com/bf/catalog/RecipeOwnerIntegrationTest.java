package com.bf.catalog;

import static com.bf.catalog.entity.enums.RecipeOwnerType.OPTION_ITEM;
import static com.bf.catalog.entity.enums.RecipeOwnerType.PRODUCT_VARIANT;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.catalog.controller.RecipeOwnerController;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.OptionGroup;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductOptionGroup;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.repository.CategoryRepository;
import com.bf.catalog.repository.OptionGroupRepository;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductOptionGroupRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.catalog.service.RecipeOwnerQueryService;
import com.bf.catalog.service.RecipeReferenceOwnerQueryService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders;
import org.springframework.test.web.servlet.result.MockMvcResultMatchers;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

@SpringBootTest(
        properties = {
            "security.internal.secret-key=test-recipe-owner-only",
            "spring.jpa.open-in-view=false"
        })
@ActiveProfiles("test")
class RecipeOwnerIntegrationTest {
    @Autowired RecipeOwnerController controller;
    @Autowired RecipeReferenceOwnerQueryService referenceOwners;
    @Autowired CategoryRepository categories;
    @Autowired ProductRepository products;
    @Autowired ProductVariantRepository variants;
    @Autowired OptionGroupRepository groups;
    @Autowired OptionItemRepository options;
    @Autowired ProductOptionGroupRepository links;
    @Autowired WebApplicationContext context;

    @AfterEach
    void clear() {
        TenantContextHolder.clear();
    }

    @Test
    @Transactional
    void returnsOnlyActiveLinkedToppingsAndRejectsForeignOwners() throws Exception {
        UUID tenant = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenant);
        var category =
                categories.save(
                        Category.builder().categoryCode("CAT").categoryName("Menu").build());
        var product =
                products.save(
                        Product.builder()
                                .category(category)
                                .productCode("TEA")
                                .productName("Tea")
                                .price(BigDecimal.TEN)
                                .unit("ly")
                                .build());
        var variant =
                variants.save(
                        ProductVariant.builder()
                                .product(product)
                                .sizeCode("M")
                                .sizeName("M")
                                .basePrice(BigDecimal.TEN)
                                .build());
        var group =
                groups.save(OptionGroup.builder().groupCode("TOP").groupName("Toppings").build());
        var topping =
                options.save(
                        OptionItem.builder()
                                .optionGroup(group)
                                .itemCode("PEARL")
                                .itemName("Pearl")
                                .isTopping(true)
                                .build());
        var ice =
                options.save(
                        OptionItem.builder()
                                .optionGroup(group)
                                .itemCode("ICE")
                                .itemName("Ice")
                                .build());
        var hidden =
                options.save(
                        OptionItem.builder()
                                .optionGroup(group)
                                .itemCode("OLD")
                                .itemName("Old")
                                .isTopping(true)
                                .isActive(false)
                                .build());
        group.getItems().add(topping);
        group.getItems().add(ice);
        group.getItems().add(hidden);
        links.save(ProductOptionGroup.builder().product(product).optionGroup(group).build());
        var result = controller.get(PRODUCT_VARIANT, variant.getId()).getBody().data();
        assertThat(result.allowedOptionItemIds()).containsExactly(topping.getId());
        var referenceContext = referenceOwners.get(variant.getId(), List.of(ice.getId()));
        assertThat(referenceContext.ownerId()).isEqualTo(variant.getId());
        assertThat(referenceContext.productId()).isEqualTo(product.getId());
        assertThat(referenceContext.allowedOptionItemIds()).containsExactly(topping.getId());
        assertThatThrownBy(() -> referenceOwners.get(variant.getId(), List.of(UUID.randomUUID())))
                .isInstanceOf(BadRequestException.class);
        assertThat(result.optionGroups()).hasSize(1);
        assertThat(result.optionGroups().getFirst().options())
                .extracting(item -> item.optionItemId())
                .containsExactlyInAnyOrder(topping.getId(), ice.getId())
                .doesNotContain(hidden.getId());
        assertThat(result.optionGroups().getFirst().groupCode()).isEqualTo("TOP");
        assertThat(result.optionGroups().getFirst().groupName()).isEqualTo("Toppings");
        assertThat(result.optionGroups().getFirst().options())
                .extracting(item -> item.itemName())
                .containsExactlyInAnyOrder("Pearl", "Ice")
                .doesNotContain("Old");
        var internalJson =
                new ObjectMapper().valueToTree(referenceContext);
        assertThat(internalJson.path("optionGroups").get(0).has("groupName")).isFalse();
        assertThat(internalJson.path("optionGroups").get(0).path("options").get(0).has("itemName"))
                .isFalse();
        assertThat(result.optionGroups().getFirst().selectionType()).isEqualTo("SINGLE");
        assertThat(result.optionGroups().getFirst().maxSelect()).isEqualTo(1);
        assertThat(controller.get(OPTION_ITEM, topping.getId()).getBody().data().active()).isTrue();
        assertThatThrownBy(() -> controller.get(OPTION_ITEM, ice.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
        var mvc =
                MockMvcBuilders.webAppContextSetup(context)
                        .apply(SecurityMockMvcConfigurers.springSecurity())
                        .build();
        mvc.perform(
                        MockMvcRequestBuilders.get(
                                        "/api/v1/products/recipe-owners/PRODUCT_VARIANT/"
                                                + variant.getId())
                                .header("X-Tenant-Id", tenant.toString())
                                .header("X-User-Id", UUID.randomUUID().toString())
                                .header("X-Internal-Secret", "test-recipe-owner-only"))
                .andExpect(MockMvcResultMatchers.status().isOk())
                .andExpect(
                        MockMvcResultMatchers.jsonPath("$.data.ownerId")
                                .value(variant.getId().toString()))
                .andExpect(
                        MockMvcResultMatchers.jsonPath("$.data.optionGroups[0].groupName")
                                .value("Toppings"))
                .andExpect(
                        MockMvcResultMatchers.jsonPath(
                                        "$.data.optionGroups[0].options[?(@.itemName =="
                                            + " 'Pearl')].itemCode")
                                .value("PEARL"));
        TenantContextHolder.setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> controller.get(PRODUCT_VARIANT, variant.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
        assertThatThrownBy(() -> controller.get(OPTION_ITEM, topping.getId()))
                .isInstanceOf(ResourceNotFoundException.class);
    }

    @Autowired RecipeOwnerQueryService query;
    @Autowired PlatformTransactionManager transactionManager;

    @Test
    void applicationQueryMaterializesLazyGraphWithoutCallerTransaction() {
        UUID tenant = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenant);
        UUID variantId =
                new TransactionTemplate(transactionManager)
                        .execute(
                                status -> {
                                    var category =
                                            categories.save(
                                                    Category.builder()
                                                            .categoryCode("C")
                                                            .categoryName("Menu")
                                                            .build());
                                    var product =
                                            products.save(
                                                    Product.builder()
                                                            .category(category)
                                                            .productCode("P")
                                                            .productName("Tea")
                                                            .price(BigDecimal.TEN)
                                                            .unit("cup")
                                                            .build());
                                    var variant =
                                            variants.save(
                                                    ProductVariant.builder()
                                                            .product(product)
                                                            .sizeCode("M")
                                                            .sizeName("M")
                                                            .basePrice(BigDecimal.TEN)
                                                            .build());
                                    var group =
                                            groups.save(
                                                    OptionGroup.builder()
                                                            .groupCode("G")
                                                            .groupName("Toppings")
                                                            .build());
                                    options.save(
                                            OptionItem.builder()
                                                    .optionGroup(group)
                                                    .itemCode("O")
                                                    .itemName("Pearl")
                                                    .isTopping(true)
                                                    .build());
                                    links.save(
                                            ProductOptionGroup.builder()
                                                    .product(product)
                                                    .optionGroup(group)
                                                    .build());
                                    return variant.getId();
                                });
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        var result = query.get(RecipeOwnerQueryService.OwnerType.PRODUCT_VARIANT, variantId);
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThat(result.optionGroups()).hasSize(1);
        assertThat(result.optionGroups().getFirst().options()).hasSize(1);
        assertThat(result.allowedOptionItemIds()).hasSize(1);
        var display =
                query.presentation(RecipeOwnerQueryService.OwnerType.PRODUCT_VARIANT, variantId);
        assertThat(display.optionGroups().getFirst().groupName()).isEqualTo("Toppings");
        assertThat(display.optionGroups().getFirst().options().getFirst().itemName())
                .isEqualTo("Pearl");
        assertThat(TransactionSynchronizationManager.isActualTransactionActive()).isFalse();
        assertThatThrownBy(() -> result.allowedOptionItemIds().clear())
                .isInstanceOf(UnsupportedOperationException.class);
    }
}
