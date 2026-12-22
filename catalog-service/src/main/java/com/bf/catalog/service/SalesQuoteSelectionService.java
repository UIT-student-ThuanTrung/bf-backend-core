package com.bf.catalog.service;

import com.bf.catalog.entity.OptionGroup;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.ProductOptionGroup;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductOptionGroupRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.exception.UnauthorizedException;

import jakarta.persistence.EntityNotFoundException;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Scoped quote eligibility only; monetary calculation and routing stay with their existing owners.
 */
@Service
public class SalesQuoteSelectionService {
    /** Invalid server-owned graph data; the existing generic handler keeps details private. */
    public static final class InvalidMetadataException extends RuntimeException {
        private static final long serialVersionUID = 1L;

        public InvalidMetadataException() {
            super("Invalid Catalog option metadata");
        }
    }

    public record Option(UUID optionItemId, BigDecimal priceDelta, String name, String groupName) {
        public Option(UUID optionItemId, BigDecimal priceDelta) {
            this(optionItemId, priceDelta, null, null);
        }
    }

    public record Selection(
            UUID variantId,
            UUID productId,
            UUID categoryId,
            BigDecimal basePrice,
            BigDecimal vatRate,
            UUID prepAreaId,
            Instant productUpdatedAt,
            List<Option> options,
            String productName,
            String variantName) {
        public Selection(UUID variantId, UUID productId, UUID categoryId, BigDecimal basePrice,
                         BigDecimal vatRate, UUID prepAreaId, Instant productUpdatedAt, List<Option> options) {
            this(variantId, productId, categoryId, basePrice, vatRate, prepAreaId, productUpdatedAt, options, null, null);
        }

        public Selection {
            options = List.copyOf(options);
        }
    }

    private final ProductVariantRepository variants;
    private final ProductOptionGroupRepository links;
    private final OptionItemRepository items;

    public SalesQuoteSelectionService(
            ProductVariantRepository variants,
            ProductOptionGroupRepository links,
            OptionItemRepository items) {
        this.variants = variants;
        this.links = links;
        this.items = items;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Selection select(UUID tenant, UUID variantId, List<UUID> selectedIds) {
        if (tenant == null) {
            throw new UnauthorizedException("Missing X-Tenant-Id header");
        }
        if (variantId == null || selectedIds == null) {
            throw invalidSelection();
        }
        Set<UUID> selected = new HashSet<>();
        for (UUID id : selectedIds) {
            if (id == null || !selected.add(id)) {
                throw invalidSelection();
            }
        }
        var variant =
                variants.findByIdAndTenantId(variantId, tenant)
                        .orElseThrow(
                                () ->
                                        new ResourceNotFoundException(
                                                "Product variant not found: " + variantId));
        if (!tenant.equals(variant.getTenantId()) || !variantId.equals(variant.getId())) {
            throw new ResourceNotFoundException("Product variant not found: " + variantId);
        }
        if (!variant.isActive()) {
            throw new BadRequestException("Product variant is inactive: " + variantId);
        }
        var product = variant.getProduct();
        if (product == null || product.getId() == null || !tenant.equals(product.getTenantId())) {
            throw new ResourceNotFoundException("Product not found");
        }
        if (product.getStatus() != ProductStatus.ACTIVE) {
            throw new BadRequestException("Product is inactive or unavailable");
        }
        try {
            if (product.getCategory() != null
                    && !tenant.equals(product.getCategory().getTenantId())) {
                throw invalidMetadata();
            }
        } catch (EntityNotFoundException filteredCategory) {
            throw invalidMetadata();
        }
        Map<UUID, OptionGroup> groups = activeGroups(tenant, product.getId());
        var selectedItems =
                selected.isEmpty()
                        ? List.<OptionItem>of()
                        : items.findByIdInAndTenantId(selectedIds, tenant);
        if (selectedItems.size() != selected.size()) {
            throw invalidSelection();
        }
        var seen = new HashSet<UUID>();
        var counts = new HashMap<UUID, Integer>();
        var options = new ArrayList<Option>();
        for (var item : selectedItems) {
            if (item == null
                    || item.getId() == null
                    || !selected.contains(item.getId())
                    || !seen.add(item.getId())
                    || !tenant.equals(item.getTenantId())
                    || !item.isActive()) {
                throw invalidSelection();
            }
            var parent = item.getOptionGroup();
            if (parent == null || parent.getId() == null || !tenant.equals(parent.getTenantId())) {
                throw invalidMetadata();
            }
            if (!parent.isActive() || !groups.containsKey(parent.getId())) {
                throw invalidSelection();
            }
            counts.merge(parent.getId(), 1, Integer::sum);
            options.add(new Option(item.getId(), item.getPriceDelta(), item.getItemName(), parent.getGroupName()));
        }
        for (var group : groups.values()) {
            int count = counts.getOrDefault(group.getId(), 0);
            // Omitted optional groups never silently select defaults, even with minSelect > 0.
            if (count == 0 && !group.isRequired()) {
                continue;
            }
            int minimum = Math.max(group.getMinSelect(), group.isRequired() ? 1 : 0);
            if (count < minimum || count > maximum(group)) {
                throw new BadRequestException(
                        "Option selection does not satisfy group constraints");
            }
        }
        return new Selection(
                variant.getId(),
                product.getId(),
                product.getCategory() == null ? null : product.getCategory().getId(),
                variant.getBasePrice(),
                product.getVatRate(),
                product.getPrepAreaId(),
                product.getUpdatedAt(),
                options, product.getProductName(), variant.getSizeName());
    }

    Map<UUID, OptionGroup> activeGroups(UUID tenant, UUID product) {
        try {
            var groups = new HashMap<UUID, OptionGroup>();
            var identities = new HashSet<UUID>();
            for (ProductOptionGroup link : links.findByTenantIdAndProductId(tenant, product)) {
                if (link == null
                        || !tenant.equals(link.getTenantId())
                        || link.getProduct() == null
                        || !product.equals(link.getProduct().getId())
                        || !tenant.equals(link.getProduct().getTenantId())) {
                    throw invalidMetadata();
                }
                var group = link.getOptionGroup();
                if (group == null
                        || group.getId() == null
                        || !tenant.equals(group.getTenantId())
                        || !identities.add(group.getId())) {
                    throw invalidMetadata();
                }
                if (!group.isActive()) {
                    continue;
                }
                String type = group.getSelectionType();
                if (!"SINGLE".equals(type) && !"MULTI".equals(type)) {
                    throw invalidMetadata();
                }
                if (group.getMinSelect() < 0
                        || group.getMaxSelect() < 0
                        || group.getMaxSelect() < group.getMinSelect()
                        || group.getMinSelect() > maximum(group)
                        || (group.isRequired() && maximum(group) < 1)) {
                    throw invalidMetadata();
                }
                groups.put(group.getId(), group);
            }
            return groups;
        } catch (EntityNotFoundException filteredMetadata) {
            // A linked group is server-owned metadata; preserve the existing unavailable outcome.
            throw invalidMetadata();
        }
    }

    int maximum(OptionGroup group) {
        return "SINGLE".equals(group.getSelectionType())
                ? Math.min(group.getMaxSelect(), 1)
                : group.getMaxSelect();
    }

    private BadRequestException invalidSelection() {
        return new BadRequestException("One or more option items not found or invalid");
    }

    private InvalidMetadataException invalidMetadata() {
        return new InvalidMetadataException();
    }
}
