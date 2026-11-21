package com.bf.kitchen.client;

import com.bf.kitchen.client.dto.BranchAvailabilityClientDto;
import com.bf.kitchen.client.dto.UpdateBranchAvailabilityClientRequest;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface CatalogIntegrationClient {

    Optional<BranchAvailabilityClientDto> updateBranchAvailability(
            UUID productId, UUID branchId, UpdateBranchAvailabilityClientRequest request);

    Optional<BranchAvailabilityClientDto> getBranchAvailability(
            UUID productId, UUID branchId);

    List<BranchAvailabilityClientDto> getBatchBranchAvailability(
            UUID branchId, List<UUID> productIds, List<UUID> categoryIds);
}
