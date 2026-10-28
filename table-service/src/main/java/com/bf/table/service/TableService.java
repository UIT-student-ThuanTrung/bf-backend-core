package com.bf.table.service;

import com.bf.table.dto.request.CreateTableRequest;
import com.bf.table.dto.request.TableStatusUpdateRequest;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.dto.response.TableOverviewResponse;

import java.util.UUID;

public interface TableService {
    TableOverviewResponse getOverview(UUID branchId);
    DiningTableResponse getTableById(UUID tableId, UUID branchId);
    DiningTableResponse createTable(CreateTableRequest request, UUID branchId);
    DiningTableResponse updateTableStatus(UUID tableId, TableStatusUpdateRequest request, UUID branchId);
    DiningTableResponse syncTableFromOrder(UUID tableId, com.bf.table.dto.request.InternalTableSyncRequest request, UUID branchId);
    com.bf.table.dto.response.TableLockResponse lockTable(UUID tableId, com.bf.table.dto.request.TableLockRequest request, UUID branchId);
    void unlockTable(UUID tableId, String lockedBy, UUID branchId);
}
