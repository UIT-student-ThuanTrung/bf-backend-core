package com.bf.catalog.service.impl;

import com.bf.catalog.dto.request.BatchAvailabilityCheckRequest;
import com.bf.catalog.dto.request.BatchBranchAvailabilityRequest;
import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.request.VariantRequest;
import com.bf.catalog.dto.response.BatchAvailabilityCheckResponse;
import com.bf.catalog.dto.response.BranchAvailabilityResponse;
import com.bf.catalog.dto.response.ProductAvailabilityLogResponse;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.dto.response.ProductVariantResponse;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductAvailabilityLog;
import com.bf.catalog.entity.ProductBranchSetting;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.AvailabilityAction;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.entity.enums.UnavailableReason;
import com.bf.catalog.mapper.ProductMapper;
import com.bf.catalog.repository.CategoryRepository;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductAvailabilityLogRepository;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.catalog.service.ProductService;
import com.bf.catalog.service.PriceActivity;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class ProductServiceImpl implements ProductService {

    private final PriceActivity priceActivity;
    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final ProductMapper productMapper;
    private final ProductVariantRepository productVariantRepository;
    private final OptionItemRepository optionItemRepository;
    private final ProductBranchSettingRepository productBranchSettingRepository;
    private final ProductAvailabilityLogRepository productAvailabilityLogRepository;

    @Autowired(required = false)
    private CatalogCodeGenerator codeGenerator;

    @Override
    @Transactional
    public ProductResponse createProduct(CreateProductRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Creating product '{}' for tenant '{}'", request.productName(), tenantId);

        String normalizedCode;
        if (request.productCode() == null || request.productCode().isBlank()) {
            normalizedCode = codeGenerator != null
                    ? codeGenerator.nextUniqueCode(tenantId, "PRODUCT", "SP", 3,
                            code -> productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, code))
                    : "SP-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        } else {
            normalizedCode = request.productCode().trim().toUpperCase();
            if (productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, normalizedCode)) {
                throw new DuplicateResourceException("Product code '" + normalizedCode + "' already exists in this store");
            }
        }

        Category category = categoryRepository.findByIdAndTenantId(request.categoryId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with ID: " + request.categoryId()));

        Product product = Product.builder()
                .tenantId(tenantId)
                .category(category)
                .productCode(normalizedCode)
                .productName(request.productName().trim())
                .price(request.price())
                .unit(request.unit().trim())
                .imageUrl(request.imageUrl() != null ? request.imageUrl().trim() : null)
                .isTopping(request.isTopping() != null ? request.isTopping() : false)
                .status(request.status() != null ? request.status() : ProductStatus.ACTIVE)
                .build();

        Product savedProduct = productRepository.save(product);

        List<ProductVariant> savedVariants = syncVariants(savedProduct, request.variants());

        log.info("Successfully created product '{}' ({}) with {} variant(s) for tenant '{}'",
                savedProduct.getProductName(), savedProduct.getId(), savedVariants.size(), tenantId);

        return productMapper.toResponse(savedProduct, productMapper.toVariantResponseList(savedVariants));
    }

    @Override
    public ProductResponse getProductById(UUID productId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        List<ProductVariant> variants = productVariantRepository != null
                ? productVariantRepository.findByProductIdOrderBySortOrderAsc(productId)
                : Collections.emptyList();

        return productMapper.toResponse(product, productMapper.toVariantResponseList(variants));
    }

    @Override
    public List<ProductResponse> getProducts(UUID categoryId, Boolean isTopping, ProductStatus status, UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        if (branchId != null) {
            BranchSecurityResolver.resolveBranchId(branchId);
        }

        Specification<Product> spec = (root, query, cb) -> cb.equal(root.get("tenantId"), tenantId);

        if (categoryId != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("category").get("id"), categoryId));
        }

        if (isTopping != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("isTopping"), isTopping));
        }

        if (status != null) {
            spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), status));
        }

        List<Product> products = productRepository.findAll(spec);
        if (products.isEmpty()) {
            return Collections.emptyList();
        }

        List<UUID> productIds = products.stream().map(Product::getId).toList();
        Map<UUID, List<ProductVariant>> variantsByProductId = productVariantRepository != null
                ? productVariantRepository.findByProductIdInOrderBySortOrderAsc(productIds).stream()
                .collect(Collectors.groupingBy(v -> v.getProduct().getId()))
                : Collections.emptyMap();

        if (branchId == null) {
            return products.stream()
                    .map(p -> productMapper.toResponse(p,
                            productMapper.toVariantResponseList(variantsByProductId.getOrDefault(p.getId(), Collections.emptyList()))))
                    .toList();
        }

        Map<UUID, ProductBranchSetting> branchSettingsByProductId = productBranchSettingRepository
                .findByTenantIdAndBranchIdAndProductIdIn(tenantId, branchId, productIds).stream()
                .collect(Collectors.toMap(s -> s.getProduct().getId(), s -> s, (s1, s2) -> s1));

        return products.stream().map(p -> {
            List<ProductVariantResponse> varResponses = productMapper.toVariantResponseList(
                    variantsByProductId.getOrDefault(p.getId(), Collections.emptyList()));

            boolean isAvailable = p.getStatus() == ProductStatus.ACTIVE;
            String reason = null;

            ProductBranchSetting setting = branchSettingsByProductId.get(p.getId());
            if (setting != null) {
                isAvailable = setting.allowsSale() && p.getStatus() == ProductStatus.ACTIVE;
                reason = setting.getUnavailableReason() != null ? setting.getUnavailableReason().name()
                        : Boolean.FALSE.equals(setting.getMenuAvailable()) ? "BRANCH_MENU_PAUSED" : null;
                if (setting.getMenuPrice() != null) {
                    var price = setting.getMenuPrice();
                    varResponses = varResponses.stream()
                            .map(v -> new ProductVariantResponse(v.id(), v.sizeCode(), v.sizeName(),
                                    price, v.sortOrder(), v.isActive()))
                            .toList();
                }
            }

            return productMapper.toResponseWithBranchStatus(p, varResponses, isAvailable, reason);
        }).toList();
    }

    @Override
    @Transactional
    public ProductResponse updateProduct(UUID productId, UpdateProductRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Updating product '{}' for tenant '{}'", productId, tenantId);

        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        String normalizedCode = request.productCode().trim().toUpperCase();
        if (productRepository.existsByTenantIdAndProductCodeIgnoreCaseAndIdNot(tenantId, normalizedCode, productId)) {
            throw new DuplicateResourceException("Product code '" + normalizedCode + "' already exists in this store");
        }
        product.setProductCode(normalizedCode);

        if (!product.getCategory().getId().equals(request.categoryId())) {
            Category category = categoryRepository.findByIdAndTenantId(request.categoryId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Category not found with ID: " + request.categoryId()));
            product.setCategory(category);
        }

        product.setProductName(request.productName().trim());
        priceActivity.prepare();
        product.setPrice(request.price());
        product.setUnit(request.unit().trim());
        product.setImageUrl(request.imageUrl() != null ? request.imageUrl().trim() : null);

        if (request.isTopping() != null) {
            product.setIsTopping(request.isTopping());
        }

        if (request.status() != null) {
            product.setStatus(request.status());
        }

        Product updatedProduct = productRepository.save(product);

        List<ProductVariant> updatedVariants;
        if (request.variants() != null) {
            updatedVariants = syncVariants(updatedProduct, request.variants());
        } else if (productVariantRepository != null) {
            updatedVariants = productVariantRepository.findByProductIdOrderBySortOrderAsc(productId);
            updatedVariants.stream()
                    .filter(variant -> "DEFAULT".equalsIgnoreCase(variant.getSizeCode()))
                    .forEach(variant -> variant.setBasePrice(updatedProduct.getPrice()));
        } else {
            updatedVariants = Collections.emptyList();
        }

        log.info("Successfully updated product '{}' ({}) for tenant '{}'",
                updatedProduct.getProductName(), productId, tenantId);

        return productMapper.toResponse(updatedProduct, productMapper.toVariantResponseList(updatedVariants));
    }

    @Override
    @Transactional
    public ProductResponse updateProductStatus(UUID productId, ProductStatus status) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Updating status to '{}' for product '{}' (tenant '{}')", status, productId, tenantId);

        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        product.setStatus(status);
        Product updatedProduct = productRepository.save(product);

        List<ProductVariant> variants = productVariantRepository != null
                ? productVariantRepository.findByProductIdOrderBySortOrderAsc(productId)
                : Collections.emptyList();

        return productMapper.toResponse(updatedProduct, productMapper.toVariantResponseList(variants));
    }

    @Override
    @Transactional
    public void deleteProduct(UUID productId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Deleting product '{}' for tenant '{}'", productId, tenantId);

        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        if (product.getIsTopping() && optionItemRepository != null) {
            List<OptionItem> linkedItems = optionItemRepository.findByTenantIdAndItemCode(tenantId, product.getProductCode());
            if (!linkedItems.isEmpty()) {
                throw new BadRequestException("Cannot delete topping product because it is currently linked to "
                        + linkedItems.size() + " option group(s). Remove it from option groups first.");
            }
        }

        // Historical orders and recipes must retain their product references.
        product.setStatus(ProductStatus.INACTIVE);
        productRepository.save(product);
        log.info("Deactivated product '{}' for tenant '{}'", productId, tenantId);
    }

    @Override
    @Transactional
    public BranchAvailabilityResponse updateBranchAvailability(UUID productId, UpdateBranchAvailabilityRequest request, UUID actorId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(request.branchId());

        log.info("Updating availability for product '{}' in branch '{}' (available={})",
                productId, effectiveBranchId, request.isAvailable());

        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        ProductBranchSetting setting = productBranchSettingRepository
                .findByTenantIdAndBranchIdAndProductId(tenantId, effectiveBranchId, productId)
                .orElseGet(() -> ProductBranchSetting.builder()
                        .tenantId(tenantId)
                        .branchId(effectiveBranchId)
                        .product(product)
                        .build());

        boolean isAvailable = Boolean.TRUE.equals(request.isAvailable());
        Instant resumeAt = null;

        if (!isAvailable) {
            if (Boolean.TRUE.equals(request.autoResumeOnNewDay()) && request.availableAgainAt() == null) {
                // Calculate next day 00:00:00 Asia/Ho_Chi_Minh
                resumeAt = ZonedDateTime.now(ZoneId.of("Asia/Ho_Chi_Minh"))
                        .toLocalDate()
                        .plusDays(1)
                        .atStartOfDay(ZoneId.of("Asia/Ho_Chi_Minh"))
                        .toInstant();
            } else {
                resumeAt = request.availableAgainAt();
            }
        }

        setting.setIsAvailable(isAvailable);
        setting.setUnavailableReason(isAvailable ? null : request.unavailableReason());
        setting.setReasonDetail(isAvailable ? null : request.reasonDetail());
        setting.setAvailableAgainAt(isAvailable ? null : resumeAt);
        setting.setUpdatedBy(actorId);

        ProductBranchSetting saved = productBranchSettingRepository.save(setting);

        // Record Audit Log
        AvailabilityAction action = isAvailable ? AvailabilityAction.RESUME_MANUAL : AvailabilityAction.MARK_UNAVAILABLE;
        ProductAvailabilityLog logEntry = ProductAvailabilityLog.builder()
                .tenantId(tenantId)
                .branchId(effectiveBranchId)
                .product(product)
                .action(action)
                .reason(isAvailable ? null : request.unavailableReason())
                .reasonDetail(isAvailable ? null : request.reasonDetail())
                .actorId(actorId)
                .build();
        productAvailabilityLogRepository.save(logEntry);

        log.info("Successfully updated branch availability: product '{}', branch '{}', isAvailable={}",
                product.getProductName(), effectiveBranchId, isAvailable);

        return new BranchAvailabilityResponse(
                saved.getId(),
                saved.getTenantId(),
                saved.getBranchId(),
                product.getId(),
                product.getProductCode(),
                product.getProductName(),
                saved.getIsAvailable(),
                saved.getUnavailableReason(),
                saved.getReasonDetail(),
                saved.getAvailableAgainAt(),
                saved.getUpdatedBy(),
                saved.getUpdatedAt()
        );
    }

    @Override
    public BranchAvailabilityResponse getBranchAvailability(UUID productId, UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);

        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        return productBranchSettingRepository
                .findByTenantIdAndBranchIdAndProductId(tenantId, effectiveBranchId, productId)
                .map(s -> new BranchAvailabilityResponse(
                        s.getId(),
                        s.getTenantId(),
                        s.getBranchId(),
                        product.getId(),
                        product.getProductCode(),
                        product.getProductName(),
                        s.getIsAvailable(),
                        s.getUnavailableReason(),
                        s.getReasonDetail(),
                        s.getAvailableAgainAt(),
                        s.getUpdatedBy(),
                        s.getUpdatedAt()
                ))
                .orElseGet(() -> new BranchAvailabilityResponse(
                        null,
                        tenantId,
                        effectiveBranchId,
                        product.getId(),
                        product.getProductCode(),
                        product.getProductName(),
                        product.getStatus() == ProductStatus.ACTIVE,
                        null,
                        null,
                        null,
                        null,
                        product.getUpdatedAt()
                ));
    }

    @Override
    public List<ProductAvailabilityLogResponse> getAvailabilityLogs(UUID productId, UUID branchId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        List<ProductAvailabilityLog> logs;
        if (branchId != null) {
            logs = productAvailabilityLogRepository.findByTenantIdAndBranchIdAndProductIdOrderByCreatedAtDesc(
                    tenantId, branchId, productId);
        } else {
            logs = productAvailabilityLogRepository.findByTenantIdAndProductIdOrderByCreatedAtDesc(tenantId, productId);
        }

        return logs.stream().map(l -> new ProductAvailabilityLogResponse(
                l.getId(),
                l.getTenantId(),
                l.getBranchId(),
                l.getProduct().getId(),
                l.getAction(),
                l.getReason(),
                l.getReasonDetail(),
                l.getActorId(),
                l.getCreatedAt()
        )).toList();
    }

    @Override
    public BatchAvailabilityCheckResponse batchCheckAvailability(BatchAvailabilityCheckRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID branchId = request.branchId();

        List<ProductBranchSetting> settings = productBranchSettingRepository
                .findByTenantIdAndBranchIdAndProductIdIn(tenantId, branchId, request.productIds());

        Map<UUID, ProductBranchSetting> settingMap = settings.stream()
                .collect(Collectors.toMap(s -> s.getProduct().getId(), s -> s, (s1, s2) -> s1));

        List<Product> products = productRepository.findByTenantIdAndIdIn(tenantId, request.productIds());
        List<BatchAvailabilityCheckResponse.UnavailableProductItem> unavailable = new ArrayList<>();

        for (Product product : products) {
            ProductBranchSetting setting = settingMap.get(product.getId());
            boolean isBranchUnavailable = setting != null && Boolean.FALSE.equals(setting.getIsAvailable());
            boolean isGlobalUnavailable = product.getStatus() != ProductStatus.ACTIVE;

            if (isBranchUnavailable) {
                unavailable.add(new BatchAvailabilityCheckResponse.UnavailableProductItem(
                        product.getId(),
                        product.getProductCode(),
                        product.getProductName(),
                        setting.getUnavailableReason() != null ? setting.getUnavailableReason().name() : "OUT_OF_STOCK",
                        setting.getReasonDetail()
                ));
            } else if (isGlobalUnavailable) {
                unavailable.add(new BatchAvailabilityCheckResponse.UnavailableProductItem(
                        product.getId(),
                        product.getProductCode(),
                        product.getProductName(),
                        product.getStatus().name(),
                        "Global product status is " + product.getStatus().name()
                ));
            }
        }

        return new BatchAvailabilityCheckResponse(branchId, unavailable);
    }

    @Override
    public List<BranchAvailabilityResponse> getBatchBranchAvailability(BatchBranchAvailabilityRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        UUID branchId = request.branchId();

        Set<Product> combinedProducts = new LinkedHashSet<>();
        if (request.productIds() != null && !request.productIds().isEmpty()) {
            combinedProducts.addAll(productRepository.findByTenantIdAndIdIn(tenantId, request.productIds()));
        }
        if (request.categoryIds() != null && !request.categoryIds().isEmpty()) {
            combinedProducts.addAll(productRepository.findByTenantIdAndCategoryIdIn(tenantId, request.categoryIds()));
        }

        if (combinedProducts.isEmpty()) {
            return Collections.emptyList();
        }

        List<UUID> allProductIds = combinedProducts.stream().map(Product::getId).toList();
        Map<UUID, ProductBranchSetting> settingsMap = productBranchSettingRepository
                .findByTenantIdAndBranchIdAndProductIdIn(tenantId, branchId, allProductIds).stream()
                .collect(Collectors.toMap(s -> s.getProduct().getId(), s -> s, (s1, s2) -> s1));

        return combinedProducts.stream().map(p -> {
            ProductBranchSetting s = settingsMap.get(p.getId());
            boolean isAvail = s != null ? Boolean.TRUE.equals(s.getIsAvailable()) && (p.getStatus() == ProductStatus.ACTIVE)
                    : (p.getStatus() == ProductStatus.ACTIVE);
            UnavailableReason reason = isAvail ? null : (s != null ? s.getUnavailableReason() : null);
            String detail = isAvail ? null : (s != null ? s.getReasonDetail() : null);
            Instant resumeAt = isAvail ? null : (s != null ? s.getAvailableAgainAt() : null);
            UUID updatedBy = s != null ? s.getUpdatedBy() : null;
            Instant updatedAt = s != null ? s.getUpdatedAt() : p.getUpdatedAt();

            return new BranchAvailabilityResponse(
                    s != null ? s.getId() : null,
                    tenantId,
                    branchId,
                    p.getId(),
                    p.getProductCode(),
                    p.getProductName(),
                    isAvail,
                    reason,
                    detail,
                    resumeAt,
                    updatedBy,
                    updatedAt
            );
        }).toList();
    }

    @Override
    @Transactional
    public int autoResumeExpiredSettings() {
        Instant now = Instant.now();
        List<ProductBranchSetting> expired = productBranchSettingRepository
                .findByIsAvailableFalseAndAvailableAgainAtBefore(now);

        if (expired.isEmpty()) {
            return 0;
        }

        log.info("Auto-resuming {} expired product branch setting(s)", expired.size());
        for (ProductBranchSetting setting : expired) {
            setting.setIsAvailable(true);
            setting.setAvailableAgainAt(null);
            setting.setUnavailableReason(null);
            setting.setReasonDetail(null);
            productBranchSettingRepository.save(setting);

            ProductAvailabilityLog logEntry = ProductAvailabilityLog.builder()
                    .tenantId(setting.getTenantId())
                    .branchId(setting.getBranchId())
                    .product(setting.getProduct())
                    .action(AvailabilityAction.RESUME_AUTO_SCHEDULE)
                    .reason(null)
                    .reasonDetail("Tự động mở lại khi sang ngày/ca mới theo lịch hẹn")
                    .actorId(null)
                    .build();
            productAvailabilityLogRepository.save(logEntry);
        }

        return expired.size();
    }

    private List<ProductVariant> syncVariants(Product product, List<VariantRequest> variantRequests) {
        if (productVariantRepository == null) {
            return Collections.emptyList();
        }

        List<ProductVariant> existingVariants = productVariantRepository.findByProductId(product.getId());
        if (existingVariants == null) {
            existingVariants = Collections.emptyList();
        }
        List<ProductVariant> result = new ArrayList<>();

        if (variantRequests != null && !variantRequests.isEmpty()) {
            // 1. Kiểm tra không cho phép trùng sizeCode trong cùng request payload
            Set<String> seenCodes = new HashSet<>();
            for (VariantRequest req : variantRequests) {
                if (req.sizeCode() == null || req.sizeCode().isBlank()) {
                    throw new BadRequestException("Variant sizeCode is required");
                }
                String code = req.sizeCode().toUpperCase().trim();
                if (!seenCodes.add(code)) {
                    throw new BadRequestException("Duplicate sizeCode '" + code + "' in variant list");
                }
            }

            Set<String> newSizeCodes = variantRequests.stream()
                    .map(r -> r.sizeCode().toUpperCase().trim())
                    .collect(Collectors.toSet());

            // 2. Xoá các biến thể cũ không còn nằm trong request mới
            List<ProductVariant> toRemove = existingVariants.stream()
                    .filter(v -> !newSizeCodes.contains(v.getSizeCode().toUpperCase().trim()))
                    .toList();
            if (!toRemove.isEmpty()) {
                productVariantRepository.deleteAll(toRemove);
            }

            // 3. Upsert các biến thể mới
            int order = 0;
            for (VariantRequest req : variantRequests) {
                String sizeCode = req.sizeCode().toUpperCase().trim();
                ProductVariant variant = existingVariants.stream()
                        .filter(v -> v.getSizeCode().equalsIgnoreCase(sizeCode))
                        .findFirst()
                        .or(() -> productVariantRepository.findByProductIdAndSizeCode(product.getId(), sizeCode))
                        .orElseGet(() -> ProductVariant.builder()
                                .tenantId(product.getTenantId())
                                .product(product)
                                .sizeCode(sizeCode)
                                .build());

                variant.setSizeName(req.sizeName() != null ? req.sizeName().trim() : sizeCode);
                variant.setBasePrice("DEFAULT".equals(sizeCode) ? product.getPrice() : req.basePrice());
                variant.setSortOrder(req.sortOrder() != null ? req.sortOrder() : order);
                variant.setActive(true);
                result.add(productVariantRepository.save(variant));
                order++;
            }
        } else {
            // Khi không truyền variant nào: dọn dẹp các biến thể khác nếu có và đảm bảo có đúng 1 DEFAULT
            List<ProductVariant> nonDefault = existingVariants.stream()
                    .filter(v -> !"DEFAULT".equalsIgnoreCase(v.getSizeCode()))
                    .toList();
            if (!nonDefault.isEmpty()) {
                productVariantRepository.deleteAll(nonDefault);
            }

            ProductVariant defaultVariant = existingVariants.stream()
                    .filter(v -> "DEFAULT".equalsIgnoreCase(v.getSizeCode()))
                    .findFirst()
                    .or(() -> productVariantRepository.findByProductIdAndSizeCode(product.getId(), "DEFAULT"))
                    .orElseGet(() -> ProductVariant.builder()
                            .tenantId(product.getTenantId())
                            .product(product)
                            .sizeCode("DEFAULT")
                            .build());

            defaultVariant.setSizeName("Tiêu chuẩn");
            defaultVariant.setBasePrice(product.getPrice());
            defaultVariant.setSortOrder(0);
            defaultVariant.setActive(true);
            result.add(productVariantRepository.save(defaultVariant));
        }

        return result;
    }
}
