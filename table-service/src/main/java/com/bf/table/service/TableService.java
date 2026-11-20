package com.bf.table.service;

import com.bf.table.dto.request.CreateTableRequest;
import com.bf.table.internal.dto.InternalTableSyncRequest;
import com.bf.table.dto.request.TableLockRequest;
import com.bf.table.dto.request.TableStatusUpdateRequest;
import com.bf.table.dto.request.UpdateTablePositionsRequest;
import com.bf.table.dto.request.UpdateTableRequest;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.dto.response.TableLockResponse;
import com.bf.table.dto.response.TableOverviewResponse;
import com.bf.table.dto.response.TableQrResponse;

import java.util.List;
import java.util.UUID;

public interface TableService {
    TableOverviewResponse getOverview(UUID branchId);
    DiningTableResponse getTableById(UUID tableId, UUID branchId);
    DiningTableResponse createTable(CreateTableRequest request, UUID branchId);
    DiningTableResponse updateTable(UUID tableId, UpdateTableRequest request, UUID branchId);
    void deleteTable(UUID tableId, UUID branchId);
    List<DiningTableResponse> updateTablePositions(UpdateTablePositionsRequest request, UUID branchId);
    DiningTableResponse updateTableStatus(UUID tableId, TableStatusUpdateRequest request, UUID branchId);
    DiningTableResponse syncTableFromOrder(UUID tableId, InternalTableSyncRequest request, UUID branchId);
    TableLockResponse lockTable(UUID tableId, TableLockRequest request, UUID branchId);
    void unlockTable(UUID tableId, String lockedBy, UUID branchId);
    TableQrResponse getTableQr(UUID tableId, UUID branchId);

    record TableAuthority(UUID tableId, UUID tenantId, UUID branchId, boolean active, String status) {}
    record TableEventRequest(UUID eventId, UUID tableId, UUID orderId, long claimEpoch, int orderVersion, String status, java.time.Instant occurredAt) {}
    record DurableAck(UUID eventId, boolean durable) {}

    TableAuthority verifyTable(UUID tableId, UUID tenantId, UUID branchId);
    DurableAck receiveTableEvent(TableEventRequest request, UUID tenantId, UUID branchId);
}
