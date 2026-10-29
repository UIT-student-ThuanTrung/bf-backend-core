package com.bf.table.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.dto.request.CreateTableRequest;
import com.bf.table.dto.request.TableStatusUpdateRequest;
import com.bf.table.dto.response.AreaResponse;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.dto.response.TableOverviewResponse;
import com.bf.table.entity.Area;
import com.bf.table.entity.DiningTable;
import com.bf.table.entity.enums.TableStatus;
import com.bf.table.mapper.TableMapper;
import com.bf.table.repository.AreaRepository;
import com.bf.table.repository.DiningTableRepository;
import com.bf.table.service.AreaService;
import com.bf.table.service.TableLockService;
import com.bf.table.service.TableRealtimePublisher;
import com.bf.table.service.TableService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class TableServiceImpl implements TableService {

    private final DiningTableRepository diningTableRepository;
    private final AreaRepository areaRepository;
    private final AreaService areaService;
    private final TableMapper tableMapper;
    private final TableRealtimePublisher tableRealtimePublisher;
    private final TableLockService tableLockService;

    @Override
    @Transactional(readOnly = true)
    public TableOverviewResponse getOverview(UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        List<AreaResponse> areas = areaService.getAreas(effectiveBranchId);

        List<DiningTable> allTables = diningTableRepository.findByBranchIdAndIsActiveTrue(effectiveBranchId);

        long totalTables = allTables.size();
        long availableCount = allTables.stream().filter(t -> t.getStatus() == TableStatus.AVAILABLE).count();
        long occupiedCount = allTables.stream().filter(t -> t.getStatus() == TableStatus.OCCUPIED).count();
        long billingCount = allTables.stream().filter(t -> t.getStatus() == TableStatus.BILLING).count();
        long reservedCount = allTables.stream().filter(t -> t.getStatus() == TableStatus.RESERVED).count();

        return new TableOverviewResponse(
                effectiveBranchId,
                totalTables,
                availableCount,
                occupiedCount,
                billingCount,
                reservedCount,
                areas
        );
    }

    @Override
    @Transactional(readOnly = true)
    public DiningTableResponse getTableById(UUID tableId, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bàn ăn với ID: " + tableId));
        return toEnhancedTableResponse(table);
    }

    @Override
    @Transactional
    public DiningTableResponse createTable(CreateTableRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);

        Area area = areaRepository.findByIdAndBranchId(request.areaId(), effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Khu vực không tồn tại trong chi nhánh này: " + request.areaId()));

        if (diningTableRepository.existsByBranchIdAndTableCode(effectiveBranchId, request.tableCode())) {
            throw new DuplicateResourceException("Mã bàn '" + request.tableCode() + "' đã tồn tại trong chi nhánh");
        }

        DiningTable table = DiningTable.builder()
                .branchId(effectiveBranchId)
                .area(area)
                .tableCode(request.tableCode().trim().toUpperCase())
                .tableName(request.tableName().trim())
                .capacity(request.capacity() != null ? request.capacity() : 4)
                .posX(request.posX() != null ? request.posX() : 0)
                .posY(request.posY() != null ? request.posY() : 0)
                .status(TableStatus.AVAILABLE)
                .currentAmount(BigDecimal.ZERO)
                .isActive(true)
                .build();

        DiningTable savedTable = diningTableRepository.save(table);
        log.info("Created table '{}' ({}) in area '{}' for branch {}",
                savedTable.getTableName(), savedTable.getTableCode(), area.getAreaName(), effectiveBranchId);

        return tableMapper.toTableResponse(savedTable);
    }

    @Override
    @Transactional
    public DiningTableResponse updateTableStatus(UUID tableId, TableStatusUpdateRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bàn ăn với ID: " + tableId));

        TableStatus newStatus = request.status();
        table.setStatus(newStatus);

        if (newStatus == TableStatus.AVAILABLE) {
            table.setCurrentOrderId(null);
            table.setCurrentOrderCode(null);
            table.setCurrentAmount(BigDecimal.ZERO);
            table.setOccupiedAt(null);
        } else if (newStatus == TableStatus.OCCUPIED && table.getOccupiedAt() == null) {
            table.setOccupiedAt(Instant.now());
        }

        DiningTable updatedTable = diningTableRepository.save(table);
        log.info("Updated table '{}' status to {} (branch: {})", updatedTable.getTableCode(), newStatus, effectiveBranchId);

        DiningTableResponse response = tableMapper.toTableResponse(updatedTable);
        tableRealtimePublisher.broadcastTableChange(updatedTable.getTenantId(), updatedTable.getBranchId(), response);

        return response;
    }

    @Override
    @Transactional
    public DiningTableResponse syncTableFromOrder(UUID tableId, com.bf.table.dto.request.InternalTableSyncRequest request, UUID branchId) {
        DiningTable table = (branchId != null)
                ? diningTableRepository.findByIdAndBranchId(tableId, branchId)
                        .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bàn ăn: " + tableId))
                : diningTableRepository.findById(tableId)
                        .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bàn ăn: " + tableId));

        TableStatus newStatus = request.status();
        table.setStatus(newStatus);

        if (newStatus == TableStatus.AVAILABLE) {
            table.setCurrentOrderId(null);
            table.setCurrentOrderCode(null);
            table.setCurrentAmount(BigDecimal.ZERO);
            table.setOccupiedAt(null);
        } else {
            if (request.orderId() != null) {
                table.setCurrentOrderId(request.orderId());
            }
            if (request.orderCode() != null) {
                table.setCurrentOrderCode(request.orderCode());
            }
            if (request.currentAmount() != null) {
                table.setCurrentAmount(request.currentAmount());
            }
            if (request.occupiedAt() != null) {
                table.setOccupiedAt(request.occupiedAt());
            } else if (table.getOccupiedAt() == null && newStatus == TableStatus.OCCUPIED) {
                table.setOccupiedAt(Instant.now());
            }
        }

        DiningTable updatedTable = diningTableRepository.save(table);
        log.info("[INTERNAL SYNC] Synced table '{}' ({}) to status {} with amount {} (orderId: {})",
                updatedTable.getTableName(), updatedTable.getTableCode(), newStatus,
                updatedTable.getCurrentAmount(), updatedTable.getCurrentOrderId());

        DiningTableResponse response = tableMapper.toTableResponse(updatedTable);
        tableRealtimePublisher.broadcastTableChange(updatedTable.getTenantId(), updatedTable.getBranchId(), response);

        return response;
    }

    @Override
    public com.bf.table.dto.response.TableLockResponse lockTable(UUID tableId, com.bf.table.dto.request.TableLockRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bàn ăn: " + tableId));

        return tableLockService.acquireLock(tableId, request.lockedBy(), table.getTenantId(), effectiveBranchId);
    }

    @Override
    public void unlockTable(UUID tableId, String lockedBy, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy bàn ăn: " + tableId));

        tableLockService.releaseLock(tableId, lockedBy, table.getTenantId(), effectiveBranchId);
    }

    private DiningTableResponse toEnhancedTableResponse(DiningTable table) {
        DiningTableResponse base = tableMapper.toTableResponse(table);
        java.util.Optional<String> lockHolder = tableLockService.getLockHolder(table.getId(), table.getTenantId(), table.getBranchId());
        if (lockHolder.isPresent()) {
            return new DiningTableResponse(
                    base.id(),
                    base.branchId(),
                    base.areaId(),
                    base.areaName(),
                    base.tableCode(),
                    base.tableName(),
                    base.capacity(),
                    base.posX(),
                    base.posY(),
                    base.status(),
                    base.currentOrderId(),
                    base.currentOrderCode(),
                    base.currentAmount(),
                    base.occupiedAt(),
                    base.occupiedMinutes(),
                    true,
                    lockHolder.get(),
                    base.version()
            );
        }
        return base;
    }

    private UUID resolveBranchId(UUID branchId) {
        if (branchId != null) {
            return branchId;
        }
        UUID contextBranchId = TenantContextHolder.getBranchId();
        if (contextBranchId != null) {
            return contextBranchId;
        }
        throw new BadRequestException("Thiếu thông tin chi nhánh (branchId hoặc header X-Branch-Id)");
    }
}
