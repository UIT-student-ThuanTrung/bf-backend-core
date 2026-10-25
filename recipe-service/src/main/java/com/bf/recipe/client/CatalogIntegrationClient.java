package com.bf.recipe.client;

import com.bf.recipe.client.dto.ProductDto;

import java.util.Optional;
import java.util.UUID;

/**
 * Client giao tiếp liên dịch vụ với catalog-service để tra cứu thông tin món ăn.
 */
public interface CatalogIntegrationClient {

    /**
     * Tra cứu món ăn theo ID, trả về Optional rỗng nếu không tìm thấy (404).
     */
    Optional<ProductDto> findProductById(UUID productId);

    /**
     * Tra cứu món ăn theo ID hoặc ném ResourceNotFoundException nếu không tìm thấy.
     */
    ProductDto getProductByIdOrThrow(UUID productId);
}

