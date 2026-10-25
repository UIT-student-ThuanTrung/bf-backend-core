package com.bf.recipe.client;

import com.bf.recipe.client.dto.RawMaterialDto;

import java.util.Optional;
import java.util.UUID;

/**
 * Client giao tiếp liên dịch vụ với inventory-service để tra cứu nguyên liệu thô và đơn vị tính lưu kho gốc.
 */
public interface InventoryIntegrationClient {

    /**
     * Tra cứu nguyên liệu theo ID, trả về Optional rỗng nếu không tìm thấy (404).
     */
    Optional<RawMaterialDto> findRawMaterialById(UUID rawMaterialId);

    /**
     * Tra cứu nguyên liệu theo ID hoặc ném ResourceNotFoundException nếu không tìm thấy.
     */
    RawMaterialDto getRawMaterialByIdOrThrow(UUID rawMaterialId);
}

