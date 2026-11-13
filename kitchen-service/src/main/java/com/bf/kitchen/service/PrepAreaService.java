package com.bf.kitchen.service;

import com.bf.kitchen.dto.request.CreatePrepAreaRequest;
import com.bf.kitchen.dto.request.UpdatePrepAreaRequest;
import com.bf.kitchen.dto.response.PrepAreaResponse;

import java.util.List;
import java.util.UUID;

public interface PrepAreaService {

    List<PrepAreaResponse> getPrepAreas(UUID branchId);

    PrepAreaResponse getPrepAreaById(UUID id, UUID branchId);

    PrepAreaResponse createPrepArea(CreatePrepAreaRequest request, UUID branchId);

    PrepAreaResponse updatePrepArea(UUID id, UpdatePrepAreaRequest request, UUID branchId);

    void deletePrepArea(UUID id, UUID branchId);
}
