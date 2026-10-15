package com.bf.catalog.service.impl;

import com.bf.catalog.dto.options.OptionsConfig;
import com.bf.catalog.dto.options.ToppingReference;
import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.mapper.ProductMapper;
import com.bf.catalog.repository.CategoryRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.service.ProductService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.persistence.criteria.Predicate;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class ProductServiceImpl implements ProductService {

    private final ProductRepository productRepository;
    private final CategoryRepository categoryRepository;
    private final ProductMapper productMapper;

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

        validateOptionsConfig(tenantId, request.optionsConfig());

        boolean isTopping = Boolean.TRUE.equals(request.isTopping());

        Product product = Product.builder()
                .tenantId(tenantId)
                .category(category)
                .productCode(normalizedCode.toUpperCase())
                .productName(request.productName().trim())
                .price(request.price())
                .unit(request.unit().trim())
                .imageUrl(request.imageUrl() != null ? request.imageUrl().trim() : null)
                .optionsConfig(request.optionsConfig())
                .isTopping(isTopping)
                .status(ProductStatus.ACTIVE)
                .build();

        Product savedProduct = productRepository.save(product);
        log.info("Successfully created product '{}' ({}) for tenant '{}'",
                savedProduct.getProductName(), savedProduct.getId(), tenantId);

        return productMapper.toResponse(savedProduct);
    }

    @Override
    public ProductResponse getProductById(UUID productId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        return productMapper.toResponse(product);
    }

    @Override
    public List<ProductResponse> getProducts(UUID categoryId, Boolean isTopping, ProductStatus status) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        Specification<Product> spec = (root, query, cb) -> {
            List<Predicate> predicates = new ArrayList<>();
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

            return cb.and(predicates.toArray(new Predicate[0]));
        };

        List<Product> products = productRepository.findAll(spec);
        return productMapper.toResponseList(products);
    }

    @Override
    @Transactional
    public ProductResponse updateProduct(UUID productId, UpdateProductRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Updating product '{}' for tenant '{}'", productId, tenantId);

        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        if (request.productCode() != null && !request.productCode().isBlank()) {
            String normalizedCode = request.productCode().trim();
            if (productRepository.existsByTenantIdAndProductCodeIgnoreCaseAndIdNot(tenantId, normalizedCode, productId)) {
                throw new DuplicateResourceException("Product code '" + normalizedCode + "' is already in use by another product");
            }
            product.setProductCode(normalizedCode.toUpperCase());
        }

        if (request.categoryId() != null && !request.categoryId().equals(product.getCategory().getId())) {
            Category category = categoryRepository.findByIdAndTenantId(request.categoryId(), tenantId)
                    .orElseThrow(() -> new ResourceNotFoundException("Category not found with ID: " + request.categoryId()));
            product.setCategory(category);
        }

        product.setProductName(request.productName().trim());
        product.setPrice(request.price());
        product.setUnit(request.unit().trim());
        product.setImageUrl(request.imageUrl() != null ? request.imageUrl().trim() : null);

        validateOptionsConfig(tenantId, request.optionsConfig());
        product.setOptionsConfig(request.optionsConfig());

        if (request.isTopping() != null) {
            product.setIsTopping(request.isTopping());
        }

        if (request.status() != null) {
            product.setStatus(request.status());
        }

        Product updatedProduct = productRepository.save(product);
        log.info("Successfully updated product '{}' ({}) for tenant '{}'",
                updatedProduct.getProductName(), productId, tenantId);

        return productMapper.toResponse(updatedProduct);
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

        return productMapper.toResponse(updatedProduct);
    }

    @Override
    @Transactional
    public void deleteProduct(UUID productId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Deleting product '{}' for tenant '{}'", productId, tenantId);

        Product product = productRepository.findByIdAndTenantId(productId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Product not found with ID: " + productId));

        // If product is a topping, verify no products are referencing it in options_config via GIN index query
        if (product.getIsTopping()) {
            String criteria = "{\"toppings\": [{\"toppingProductId\": \"" + productId + "\"}]}";
            List<Product> productsUsingTopping = productRepository.findProductsByOptionCriteria(tenantId, criteria);
            if (!productsUsingTopping.isEmpty()) {
                throw new BadRequestException("Cannot delete topping product because it is currently linked to "
                        + productsUsingTopping.size() + " product(s). Remove it from their options first.");
            }
        }

        productRepository.delete(product);
        log.info("Successfully deleted product '{}' for tenant '{}'", productId, tenantId);
    }

    private void validateOptionsConfig(UUID tenantId, OptionsConfig optionsConfig) {
        if (optionsConfig == null || optionsConfig.toppings() == null || optionsConfig.toppings().isEmpty()) {
            return;
        }

        for (ToppingReference toppingRef : optionsConfig.toppings()) {
            if (toppingRef.toppingProductId() == null) {
                throw new BadRequestException("Topping product ID is required in optionsConfig.toppings");
            }

            Product toppingProduct = productRepository.findByIdAndTenantId(toppingRef.toppingProductId(), tenantId)
                    .orElseThrow(() -> new BadRequestException("Topping product with ID '"
                            + toppingRef.toppingProductId() + "' does not exist in this store"));

            if (!toppingProduct.getIsTopping()) {
                throw new BadRequestException("Product '" + toppingProduct.getProductName()
                        + "' is not registered as a topping and cannot be added to topping options");
            }
        }
    }
}
