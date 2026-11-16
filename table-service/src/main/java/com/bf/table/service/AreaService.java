package com.bf.table.service;

import com.bf.table.dto.request.CreateAreaRequest;
import com.bf.table.dto.request.UpdateAreaRequest;
import com.bf.table.dto.response.AreaResponse;

import java.util.List;
import java.util.UUID;

public interface AreaService {
    List<AreaResponse> getAreas(UUID branchId);
    AreaResponse createArea(CreateAreaRequest request, UUID branchId);
    AreaResponse updateArea(UUID areaId, UpdateAreaRequest request, UUID branchId);
    void deleteArea(UUID areaId, UUID branchId);
}
