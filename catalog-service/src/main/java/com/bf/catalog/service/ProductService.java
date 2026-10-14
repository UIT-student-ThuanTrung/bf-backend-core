package com.bf.catalog.service;

import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.enums.ProductStatus;

import java.util.List;
import java.util.UUID;

public interface ProductService {

    ProductResponse createProduct(UUID tenantId, CreateProductRequest request);

    ProductResponse getProductById(UUID tenantId, UUID productId);

    List<ProductResponse> getProducts(UUID tenantId, UUID categoryId, Boolean isTopping, ProductStatus status);

    ProductResponse updateProduct(UUID tenantId, UUID productId, UpdateProductRequest request);

    ProductResponse updateProductStatus(UUID tenantId, UUID productId, ProductStatus status);

    void deleteProduct(UUID tenantId, UUID productId);

    /**
     * Temporary legacy adapter for Spring Cloud Contract test verification until Phase 7.
     */
    ProductResponse getProductById(Long id);
}
