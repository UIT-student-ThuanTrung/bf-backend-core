package com.bf.catalog;

import com.bf.catalog.controller.RecipeOwnerController;
import com.bf.catalog.entity.*;
import com.bf.catalog.repository.*;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import java.math.BigDecimal;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static com.bf.catalog.controller.RecipeOwnerController.OwnerType.*;

@SpringBootTest(properties = "security.internal.secret-key=test-recipe-owner-only") @ActiveProfiles("test") @Transactional
class RecipeOwnerIntegrationTest {
    @Autowired RecipeOwnerController controller;
    @Autowired CategoryRepository categories;
    @Autowired ProductRepository products;
    @Autowired ProductVariantRepository variants;
    @Autowired OptionGroupRepository groups;
    @Autowired OptionItemRepository options;
    @Autowired ProductOptionGroupRepository links;
    @Autowired WebApplicationContext context;
    @AfterEach void clear() { TenantContextHolder.clear(); }
    @Test void returnsOnlyActiveLinkedToppingsAndRejectsForeignOwners() throws Exception {
        UUID tenant = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenant);
        var category = categories.save(Category.builder().categoryCode("CAT").categoryName("Menu").build());
        var product = products.save(Product.builder().category(category).productCode("TEA").productName("Tea")
                .price(BigDecimal.TEN).unit("ly").build());
        var variant = variants.save(ProductVariant.builder().product(product).sizeCode("M").sizeName("M")
                .basePrice(BigDecimal.TEN).build());
        var group = groups.save(OptionGroup.builder().groupCode("TOP").groupName("Toppings").build());
        var topping = options.save(OptionItem.builder().optionGroup(group).itemCode("PEARL").itemName("Pearl").isTopping(true).build());
        var ice = options.save(OptionItem.builder().optionGroup(group).itemCode("ICE").itemName("Ice").build());
        var hidden = options.save(OptionItem.builder().optionGroup(group).itemCode("OLD").itemName("Old").isTopping(true).isActive(false).build());
        group.getItems().add(topping);
        group.getItems().add(ice);
        group.getItems().add(hidden);
        links.save(ProductOptionGroup.builder().product(product).optionGroup(group).build());
        var result = controller.get(PRODUCT_VARIANT,variant.getId()).data();
        assertThat(result.allowedOptionItemIds()).containsExactly(topping.getId());
        assertThat(result.optionGroups()).hasSize(1);
        assertThat(result.optionGroups().getFirst().options()).extracting(item -> item.optionItemId())
                .containsExactlyInAnyOrder(topping.getId(), ice.getId()).doesNotContain(hidden.getId());
        assertThat(result.optionGroups().getFirst().selectionType()).isEqualTo("SINGLE");
        assertThat(result.optionGroups().getFirst().maxSelect()).isEqualTo(1);
        assertThat(controller.get(OPTION_ITEM,topping.getId()).data().active()).isTrue();
        assertThatThrownBy(() -> controller.get(OPTION_ITEM,ice.getId()))
                .isInstanceOf(com.bf.common.exception.ResourceNotFoundException.class);
        var mvc = MockMvcBuilders.webAppContextSetup(context)
                .apply(org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity()).build();
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get(
                "/api/v1/products/recipe-owners/PRODUCT_VARIANT/"+variant.getId())
                .header("X-Tenant-Id", tenant.toString()).header("X-User-Id", UUID.randomUUID().toString())
                .header("X-Internal-Secret", "test-recipe-owner-only"))
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk())
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath("$.data.ownerId").value(variant.getId().toString()));
        TenantContextHolder.setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> controller.get(PRODUCT_VARIANT,variant.getId()))
                .isInstanceOf(com.bf.common.exception.ResourceNotFoundException.class);
        assertThatThrownBy(() -> controller.get(OPTION_ITEM,topping.getId()))
                .isInstanceOf(com.bf.common.exception.ResourceNotFoundException.class);
    }
}
