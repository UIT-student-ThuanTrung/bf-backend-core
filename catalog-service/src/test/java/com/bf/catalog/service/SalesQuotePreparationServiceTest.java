package com.bf.catalog.service;

import com.bf.catalog.service.impl.SalesQuotePreparationService;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import com.bf.catalog.entity.ProductBranchSetting;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.common.exception.BadRequestException;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SalesQuotePreparationServiceTest {
    private final UUID tenant = UUID.randomUUID();
    private final UUID branch = UUID.randomUUID();
    private final UUID variant = UUID.randomUUID();
    private final UUID product = UUID.randomUUID();
    private final UUID category = UUID.randomUUID();
    private final List<UUID> selectedIds = List.of(UUID.randomUUID(), UUID.randomUUID());
    private final SalesQuoteSelectionService selections = mock(SalesQuoteSelectionService.class);
    private final ProductBranchSettingRepository branches = mock(ProductBranchSettingRepository.class);
    private final SalesQuotePreparationService preparation = new SalesQuotePreparationService(selections, branches);

    @Test
    void missingBranchSettingPreservesTheExactMaterializedSnapshotAndOptionOrder() {
        var snapshot = selection(category);
        when(selections.select(tenant, variant, selectedIds)).thenReturn(snapshot);
        when(branches.findByTenantIdAndBranchIdAndProductId(tenant, branch, product)).thenReturn(Optional.empty());

        var result = preparation.prepare(tenant, branch, variant, selectedIds);

        assertThat(result).isSameAs(snapshot);
        assertThat(result.options()).extracting(SalesQuoteSelectionService.Option::optionItemId)
                .containsExactly(selectedIds.get(1), selectedIds.get(0));
        verify(branches).findByTenantIdAndBranchIdAndProductId(tenant, branch, product);
        verifyNoMoreInteractions(branches);
    }

    @Test
    void explicitlyAvailableSettingPreservesTheSnapshot() {
        var snapshot = selection(category);
        when(selections.select(tenant, variant, selectedIds)).thenReturn(snapshot);
        when(branches.findByTenantIdAndBranchIdAndProductId(tenant, branch, product))
                .thenReturn(Optional.of(ProductBranchSetting.builder().isAvailable(true).build()));
        assertThat(preparation.prepare(tenant, branch, variant, selectedIds)).isSameAs(snapshot);
        verify(branches).findByTenantIdAndBranchIdAndProductId(tenant, branch, product);
        verifyNoMoreInteractions(branches);
    }

    @Test
    void unavailableSettingKeepsTheExistingBusinessFailure() {
        when(selections.select(tenant, variant, selectedIds)).thenReturn(selection(category));
        when(branches.findByTenantIdAndBranchIdAndProductId(tenant, branch, product))
                .thenReturn(Optional.of(ProductBranchSetting.builder().isAvailable(false).build()));
        assertThatThrownBy(() -> preparation.prepare(tenant, branch, variant, selectedIds))
                .isInstanceOf(BadRequestException.class)
                .hasMessage("Product is temporarily out of stock at this branch");
        verify(branches).findByTenantIdAndBranchIdAndProductId(tenant, branch, product);
        verifyNoMoreInteractions(branches);
    }

    @Test
    void missingCategoryPrecedesEvenAnUnavailableSetting() {
        when(selections.select(tenant, variant, selectedIds)).thenReturn(selection(null));
        when(branches.findByTenantIdAndBranchIdAndProductId(tenant, branch, product))
                .thenReturn(Optional.of(ProductBranchSetting.builder().isAvailable(false).build()));
        assertThatThrownBy(() -> preparation.prepare(tenant, branch, variant, selectedIds))
                .isInstanceOf(SalesQuotePreparationService.IdentityUnavailableException.class);
        verifyNoInteractions(branches);
    }

    @Test
    void selectionFailureNeverLooksUpAvailability() {
        var failure = new BadRequestException("Invalid selection");
        when(selections.select(tenant, variant, selectedIds)).thenThrow(failure);
        assertThatThrownBy(() -> preparation.prepare(tenant, branch, variant, selectedIds)).isSameAs(failure);
        verifyNoInteractions(branches);
    }

    private SalesQuoteSelectionService.Selection selection(UUID categoryId) {
        return new SalesQuoteSelectionService.Selection(variant, product, categoryId,
                new BigDecimal("45000.50"), new BigDecimal("8.00"), UUID.randomUUID(), Instant.EPOCH,
                List.of(new SalesQuoteSelectionService.Option(selectedIds.get(1), new BigDecimal("50.50")),
                        new SalesQuoteSelectionService.Option(selectedIds.get(0), new BigDecimal("100.50"))));
    }
}
