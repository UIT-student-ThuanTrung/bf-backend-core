package com.bf.table.client;

import com.bf.table.internal.dto.InternalTableSyncRequest;
import com.bf.table.dto.response.DiningTableResponse;

import java.util.Optional;
import java.util.UUID;

public interface TableIntegrationClient {

    Optional<DiningTableResponse> syncTableStatus(UUID tableId, UUID branchId, InternalTableSyncRequest request);

    Optional<DiningTableResponse> syncTableStatus(UUID tableId, InternalTableSyncRequest request);
}
