package com.bf.catalog.service;

import com.bf.catalog.dto.response.PosOptionsResponse;
import com.bf.catalog.dto.response.PosOptionsResponse.PosOptionGroup;
import com.bf.catalog.dto.response.PosOptionsResponse.PosOptionItem;
import com.bf.catalog.entity.OptionGroup;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class PosOptionsService {
    private final ProductRepository products;
    private final ProductBranchSettingRepository settings;
    private final SalesQuoteSelectionService selections;
    private final OptionItemRepository items;

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public PosOptionsResponse get(UUID productId) {
        var tenant = TenantContextHolder.requireTenantId();
        var branch = BranchSecurityResolver.resolveBranchId(null);
        var product = products.findByIdAndTenantId(productId, tenant)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found"));
        var setting = settings.findByTenantIdAndBranchIdAndProductId(tenant, branch, productId).orElse(null);
        if (product.getStatus() != ProductStatus.ACTIVE
                || (setting != null && !setting.allowsSale())) {
            var reason = setting != null && setting.getUnavailableReason() != null
                    ? setting.getUnavailableReason().name()
                    : setting != null && Boolean.FALSE.equals(setting.getMenuAvailable())
                            ? "BRANCH_MENU_PAUSED" : product.getStatus().name();
            return new PosOptionsResponse(tenant, branch, productId, false, reason, List.of());
        }
        var groups = selections.activeGroups(tenant, productId);
        var choices = new HashMap<UUID, List<PosOptionItem>>();
        if (!groups.isEmpty()) {
            for (var item : items.findByTenantIdAndOptionGroupIdInAndIsActiveTrueOrderBySortOrderAscIdAsc(
                    tenant, groups.keySet())) {
                var group = item.getOptionGroup();
                if (!tenant.equals(group.getTenantId()) || !groups.containsKey(group.getId())
                        || !tenant.equals(item.getTenantId()) || !item.isActive()) {
                    throw new SalesQuoteSelectionService.InvalidMetadataException();
                }
                choices.computeIfAbsent(group.getId(), ignored -> new ArrayList<>())
                        .add(new PosOptionItem(item.getId(), item.getItemName(), item.getPriceDelta(), item.isTopping()));
            }
        }
        var menu = groups.values().stream()
                .sorted(Comparator.comparingInt(OptionGroup::getSortOrder).thenComparing(OptionGroup::getId))
                .map(group -> new PosOptionGroup(group.getId(), group.getGroupName(), group.isRequired(),
                        Math.max(group.getMinSelect(), group.isRequired() ? 1 : 0),
                        selections.maximum(group), choices.getOrDefault(group.getId(), List.of())))
                .toList();
        return new PosOptionsResponse(tenant, branch, productId, true, null, menu);
    }
}
