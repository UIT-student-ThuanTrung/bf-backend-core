package com.bf.catalog.service;

import com.bf.catalog.entity.OptionGroup;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductOptionGroup;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductOptionGroupRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class SalesQuoteSelectionServiceTest {
    private final UUID tenant = UUID.randomUUID(), variantId = UUID.randomUUID(), productId = UUID.randomUUID();
    private final ProductVariantRepository variants = mock(ProductVariantRepository.class);
    private final ProductOptionGroupRepository links = mock(ProductOptionGroupRepository.class);
    private final OptionItemRepository items = mock(OptionItemRepository.class);
    private final SalesQuoteSelectionService service = new SalesQuoteSelectionService(variants, links, items);
    private Product product;
    private ProductVariant variant;
    private OptionGroup group;
    private ProductOptionGroup link;
    private OptionItem first, second;

    @Test
    void materializesCatalogCategoryAndRejectsForeignCategoryBeforeSelection() {
        UUID category = UUID.randomUUID();
        product.setCategory(Category.builder().id(category).tenantId(tenant).build());
        assertThat(service.select(tenant, variantId, List.of()).categoryId()).isEqualTo(category);
        product.getCategory().setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> service.select(tenant, variantId, List.of()))
                .isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
    }

    @BeforeEach
    void fixture() {
        product = Product.builder().id(productId).tenantId(tenant).status(ProductStatus.ACTIVE)
                .vatRate(new BigDecimal("8.00")).prepAreaId(UUID.randomUUID()).updatedAt(Instant.EPOCH).build();
        variant = ProductVariant.builder().id(variantId).tenantId(tenant).product(product)
                .basePrice(new BigDecimal("45000")).build();
        group = OptionGroup.builder().id(UUID.randomUUID()).tenantId(tenant).selectionType("SINGLE").build();
        link = ProductOptionGroup.builder().id(UUID.randomUUID()).tenantId(tenant).product(product).optionGroup(group).build();
        first = item(group);
        second = item(group);
        when(variants.findByIdAndTenantId(variantId, tenant)).thenReturn(Optional.of(variant));
        when(links.findByTenantIdAndProductId(tenant, productId)).thenReturn(List.of(link));
    }

    private OptionItem item(OptionGroup parent) {
        return OptionItem.builder().id(UUID.randomUUID()).tenantId(tenant).optionGroup(parent)
                .priceDelta(new BigDecimal("5000")).build();
    }

    private SalesQuoteSelectionService.Selection select(OptionItem... options) {
        List<UUID> ids = Arrays.stream(options).map(OptionItem::getId).toList();
        when(items.findByIdInAndTenantId(ids, tenant)).thenReturn(List.of(options));
        return service.select(tenant, variantId, ids);
    }

    @Test
    void materializesRawFactsAndImmutableOptionsWithoutRounding() {
        first.setItemName("Trân châu");
        first.setPriceDelta(new BigDecimal("5.50"));
        var selected = select(first);
        assertThat(selected.variantId()).isEqualTo(variantId);
        assertThat(selected.productId()).isEqualTo(productId);
        assertThat(selected.basePrice()).isEqualTo(variant.getBasePrice());
        assertThat(selected.vatRate()).isEqualTo(product.getVatRate());
        assertThat(selected.prepAreaId()).isEqualTo(product.getPrepAreaId());
        assertThat(selected.productUpdatedAt()).isEqualTo(Instant.EPOCH);
        assertThat(selected.options()).hasSize(1);
        assertThat(selected.options().getFirst().optionItemId()).isEqualTo(first.getId());
        assertThat(selected.options().getFirst().priceDelta()).isEqualByComparingTo("5.50");
        assertThat(selected.options().getFirst().name()).isEqualTo("Trân châu");
        first.setPriceDelta(BigDecimal.ZERO);
        assertThat(selected.options().getFirst().priceDelta()).isEqualTo(new BigDecimal("5.50"));
        assertThatThrownBy(() -> selected.options().clear()).isInstanceOf(UnsupportedOperationException.class);
    }

    @Test
    void preservesRepositoryOptionOrderAndBothOptionKinds() {
        group.setSelectionType("MULTI");
        group.setMaxSelect(2);
        first.setTopping(true);
        second.setTopping(false);
        var ids = List.of(first.getId(), second.getId());
        when(items.findByIdInAndTenantId(ids, tenant)).thenReturn(List.of(second, first));
        assertThat(service.select(tenant, variantId, ids).options()).extracting(SalesQuoteSelectionService.Option::optionItemId)
                .containsExactly(second.getId(), first.getId());
    }

    @Test
    void malformedInputFailsBeforeRepositoryAccess() {
        for (List<UUID> ids : Arrays.asList(null, Arrays.asList((UUID) null), List.of(first.getId(), first.getId()))) {
            assertThatThrownBy(() -> service.select(tenant, variantId, ids)).isInstanceOf(BadRequestException.class);
        }
        assertThatThrownBy(() -> service.select(tenant, null, List.of())).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.select(null, variantId, List.of())).isInstanceOf(UnauthorizedException.class);
        verifyNoInteractions(variants, links, items);
    }

    @Test
    void foreignVariantOrProductIsNotFound() {
        variant.setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> service.select(tenant, variantId, List.of())).isInstanceOf(ResourceNotFoundException.class);
        variant.setTenantId(tenant);
        product.setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> service.select(tenant, variantId, List.of())).isInstanceOf(ResourceNotFoundException.class);
        verifyNoInteractions(links, items);
    }

    @Test
    void missingVariantOrProductIsNotFound() {
        when(variants.findByIdAndTenantId(variantId, tenant)).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.select(tenant, variantId, List.of())).isInstanceOf(ResourceNotFoundException.class);
        when(variants.findByIdAndTenantId(variantId, tenant)).thenReturn(Optional.of(variant));
        variant.setProduct(null);
        assertThatThrownBy(() -> service.select(tenant, variantId, List.of())).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void inactiveVariantAndUnavailableProductRemainRejected() {
        variant.setActive(false);
        assertThatThrownBy(() -> select(first)).isInstanceOf(BadRequestException.class);
        variant.setActive(true);
        for (ProductStatus status : List.of(ProductStatus.INACTIVE, ProductStatus.OUT_OF_STOCK)) {
            product.setStatus(status);
            assertThatThrownBy(() -> select(first)).isInstanceOf(BadRequestException.class);
        }
    }

    @Test
    void optionalEmptyDoesNotQueryItemsOrSelectDefaults() {
        first.setDefault(true);
        group.setSelectionType("MULTI");
        group.setMinSelect(2);
        group.setMaxSelect(3);
        assertThat(service.select(tenant, variantId, List.of()).options()).isEmpty();
        verify(items, never()).findByIdInAndTenantId(any(), any());
        assertThatThrownBy(() -> select(first)).isInstanceOf(BadRequestException.class);
        assertThat(select(first, second).options()).hasSize(2);
    }

    @Test
    void requiredZeroMinimumStillRequiresOneAndSingleCapsAtOne() {
        group.setRequired(true);
        group.setMaxSelect(5);
        assertThatThrownBy(() -> service.select(tenant, variantId, List.of())).isInstanceOf(BadRequestException.class);
        assertThat(select(first).options()).hasSize(1);
        assertThatThrownBy(() -> select(first, second)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void multiCountsArePerGroupAndRespectBothBounds() {
        group.setSelectionType("MULTI");
        group.setRequired(true);
        group.setMinSelect(2);
        group.setMaxSelect(2);
        assertThatThrownBy(() -> select(first)).isInstanceOf(BadRequestException.class);
        assertThat(select(first, second).options()).hasSize(2);
        var third = item(group);
        assertThatThrownBy(() -> select(first, second, third)).isInstanceOf(BadRequestException.class);
        var other = OptionGroup.builder().id(UUID.randomUUID()).tenantId(tenant)
                .selectionType("MULTI").minSelect(1).maxSelect(2).isRequired(true).build();
        var otherLink = ProductOptionGroup.builder().id(UUID.randomUUID()).tenantId(tenant).product(product).optionGroup(other).build();
        when(links.findByTenantIdAndProductId(tenant, productId)).thenReturn(List.of(link, otherLink));
        assertThatThrownBy(() -> select(first, second)).isInstanceOf(BadRequestException.class);
        assertThat(select(first, second, item(other)).options()).hasSize(3);
    }

    @Test
    void unlinkedAndInactiveGroupOrItemCannotSupplySelection() {
        when(links.findByTenantIdAndProductId(tenant, productId)).thenReturn(List.of());
        assertThatThrownBy(() -> select(first)).isInstanceOf(BadRequestException.class);
        when(links.findByTenantIdAndProductId(tenant, productId)).thenReturn(List.of(link));
        group.setActive(false);
        assertThatThrownBy(() -> select(first)).isInstanceOf(BadRequestException.class);
        assertThat(service.select(tenant, variantId, List.of()).options()).isEmpty();
        group.setActive(true);
        first.setActive(false);
        assertThatThrownBy(() -> select(first)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void missingForeignAndUnexpectedItemResultsCannotPass() {
        var ids = List.of(first.getId());
        when(items.findByIdInAndTenantId(ids, tenant)).thenReturn(List.of());
        assertThatThrownBy(() -> service.select(tenant, variantId, ids)).isInstanceOf(BadRequestException.class);
        first.setTenantId(UUID.randomUUID());
        when(items.findByIdInAndTenantId(ids, tenant)).thenReturn(List.of(first));
        assertThatThrownBy(() -> service.select(tenant, variantId, ids)).isInstanceOf(BadRequestException.class);
        first.setTenantId(tenant);
        when(items.findByIdInAndTenantId(ids, tenant)).thenReturn(List.of(second));
        assertThatThrownBy(() -> service.select(tenant, variantId, ids)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void malformedRelationshipMetadataFailsClosed() {
        link.setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
        link.setTenantId(tenant);
        group.setTenantId(UUID.randomUUID());
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
        group.setTenantId(tenant);
        link.setProduct(null);
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
    }

    @Test
    void duplicateLinkedDefinitionsFailClosed() {
        when(links.findByTenantIdAndProductId(tenant, productId)).thenReturn(List.of(link, link));
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
    }

    @Test
    void invalidGroupMetadataIsNeverNormalizedIntoSuccess() {
        group.setSelectionType("UNKNOWN");
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
        group.setSelectionType(null);
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
        group.setSelectionType("MULTI");
        group.setMinSelect(-1);
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
        group.setMinSelect(2);
        group.setMaxSelect(1);
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
        group.setSelectionType("SINGLE");
        group.setMaxSelect(3);
        assertThatThrownBy(() -> select(first)).isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
        group.setMinSelect(0);
        group.setMaxSelect(0);
        group.setRequired(true);
        assertThatThrownBy(() -> service.select(tenant, variantId, List.of()))
                .isInstanceOf(SalesQuoteSelectionService.InvalidMetadataException.class);
    }
}
