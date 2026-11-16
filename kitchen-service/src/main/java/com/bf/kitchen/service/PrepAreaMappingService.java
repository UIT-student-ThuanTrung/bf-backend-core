package com.bf.kitchen.service;

import com.bf.kitchen.dto.request.AssignMappingRequest;
import com.bf.kitchen.dto.response.PrepAreaMappingResponse;
import com.bf.kitchen.entity.PrepArea;

import java.util.List;
import java.util.UUID;

public interface PrepAreaMappingService {

    List<PrepAreaMappingResponse> getMappings(UUID prepAreaId, UUID branchId);

    List<PrepAreaMappingResponse> assignMappings(UUID prepAreaId, AssignMappingRequest request, UUID branchId);

    void deleteMapping(UUID prepAreaId, UUID mappingId, UUID branchId);

    PrepArea resolvePrepArea(UUID branchId, UUID productId, UUID categoryId);
}
