package com.bf.catalog.service;

import com.bf.catalog.dto.request.BatchAvailabilityCheckRequest;
import com.bf.catalog.dto.request.BatchBranchAvailabilityRequest;
import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.response.BatchAvailabilityCheckResponse;
import com.bf.catalog.dto.response.BranchAvailabilityResponse;
import com.bf.catalog.dto.response.ProductAvailabilityLogResponse;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.enums.ProductStatus;

import java.util.List;
import java.util.UUID;

public interface ProductService {

    ProductResponse createProduct(CreateProductRequest request);

    ProductResponse getProductById(UUID productId);

    List<ProductResponse> getProducts(UUID categoryId, Boolean isTopping, ProductStatus status, UUID branchId);

    ProductResponse updateProduct(UUID productId, UpdateProductRequest request);

    ProductResponse updateProductStatus(UUID productId, ProductStatus status);

    void deleteProduct(UUID productId);

    BranchAvailabilityResponse updateBranchAvailability(UUID productId, UpdateBranchAvailabilityRequest request, UUID actorId);

    BranchAvailabilityResponse getBranchAvailability(UUID productId, UUID branchId);

    List<ProductAvailabilityLogResponse> getAvailabilityLogs(UUID productId, UUID branchId);

    BatchAvailabilityCheckResponse batchCheckAvailability(BatchAvailabilityCheckRequest request);

    List<BranchAvailabilityResponse> getBatchBranchAvailability(BatchBranchAvailabilityRequest request);

    int autoResumeExpiredSettings();
}
