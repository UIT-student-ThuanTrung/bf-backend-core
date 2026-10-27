package com.bf.catalog.service.impl;

import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.request.VariantRequest;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.mapper.ProductMapper;
import com.bf.catalog.repository.CategoryRepository;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.catalog.service.ProductService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@Slf4j
@Transactional(readOnly = true)
public class ProductServiceImpl implements ProductService {

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final ProductMapper productMapper;
    private final ProductVariantRepository productVariantRepository;
    private final OptionItemRepository optionItemRepository;

    @Autowired
    public ProductServiceImpl(ProductRepository productRepository,
                              CategoryRepository categoryRepository,
                              ProductMapper productMapper,
                              ProductVariantRepository productVariantRepository,
                              OptionItemRepository optionItemRepository) {
        this.productRepository = productRepository;
        this.categoryRepository = categoryRepository;
        this.productMapper = productMapper;
        this.productVariantRepository = productVariantRepository;
        this.optionItemRepository = optionItemRepository;
    }

    public ProductServiceImpl(ProductRepository productRepository,
                              CategoryRepository categoryRepository,
                              ProductMapper productMapper) {
        this(productRepository, categoryRepository, productMapper, null, null);
    }

    @Override
    @Transactional
    public ProductResponse createProduct(CreateProductRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Creating product '{}' with code '{}' for tenant '{}'",
                request.productName(), request.productCode(), tenantId);

        String normalizedCode = request.productCode().trim();
        if (productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, normalizedCode)) {
            throw new DuplicateResourceException("Product code '" + normalizedCode + "' already exists in this store");
        }

        Category category = categoryRepository.findByIdAndTenantId(request.categoryId(), tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with ID: " + request.categoryId()));

        boolean isTopping = Boolean.TRUE.equals(request.isTopping());

        Product product = Product.builder()
                .tenantId(tenantId)
                .category(category)
                .productCode(normalizedCode.toUpperCase())
                .productName(request.productName().trim())
                .price(request.price())
                .unit(request.unit().trim())
                .imageUrl(request.imageUrl() != null ? request.imageUrl().trim() : null)
                .isTopping(isTopping)
                .status(ProductStatus.ACTIVE)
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
    public List<ProductResponse> getProducts(UUID categoryId, Boolean isTopping, ProductStatus status) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.debug("Fetching products with filter: categoryId={}, isTopping={}, status={} for tenant '{}'",
                categoryId, isTopping, status, tenantId);

        Specification<Product> spec = (root, query, cb) -> {
            List<jakarta.persistence.criteria.Predicate> predicates = new ArrayList<>();
            predicates.add(cb.equal(root.get("tenantId"), tenantId));

            if (categoryId != null) {
                predicates.add(cb.equal(root.get("category").get("id"), categoryId));
            }
            if (isTopping != null) {
                predicates.add(cb.equal(root.get("isTopping"), isTopping));
            }
            if (status != null) {
                predicates.add(cb.equal(root.get("status"), status));
            }

            return cb.and(predicates.toArray(new jakarta.persistence.criteria.Predicate[0]));
        };

        List<Product> products = productRepository.findAll(spec);
        if (products.isEmpty()) {
            return Collections.emptyList();
        }

        List<UUID> productIds = products.stream().map(Product::getId).toList();
        Map<UUID, List<ProductVariant>> variantsByProductId = productVariantRepository != null
                ? productVariantRepository.findByProductIdInOrderBySortOrderAsc(productIds).stream()
                        .collect(Collectors.groupingBy(v -> v.getProduct().getId()))
                : Collections.emptyMap();

        return products.stream()
                .map(p -> productMapper.toResponse(
                        p,
                        productMapper.toVariantResponseList(variantsByProductId.getOrDefault(p.getId(), Collections.emptyList()))
                ))
                .toList();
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

        productRepository.delete(product);
        log.info("Successfully deleted product '{}' for tenant '{}'", productId, tenantId);
    }

    private List<ProductVariant> syncVariants(Product product, List<VariantRequest> variantRequests) {
        if (productVariantRepository == null) {
            return Collections.emptyList();
        }
        List<ProductVariant> result = new ArrayList<>();
        if (variantRequests != null && !variantRequests.isEmpty()) {
            int order = 0;
            for (VariantRequest req : variantRequests) {
                String sizeCode = req.sizeCode().toUpperCase().trim();
                ProductVariant variant = productVariantRepository.findByProductIdAndSizeCode(product.getId(), sizeCode)
                        .orElseGet(() -> ProductVariant.builder()
                                .tenantId(product.getTenantId())
                                .product(product)
                                .sizeCode(sizeCode)
                                .build());
                variant.setSizeName(req.sizeName().trim());
                variant.setBasePrice(req.basePrice());
                variant.setSortOrder(req.sortOrder() != null ? req.sortOrder() : order++);
                variant.setActive(true);
                result.add(productVariantRepository.save(variant));
            }
        } else {
            ProductVariant defaultVariant = productVariantRepository.findByProductIdAndSizeCode(product.getId(), "DEFAULT")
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
