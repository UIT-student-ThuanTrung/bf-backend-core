package com.bf.table.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.dto.request.CreateTableRequest;
import com.bf.table.internal.dto.InternalTableSyncRequest;
import com.bf.table.dto.request.TableLockRequest;
import com.bf.table.dto.request.TablePositionItem;
import com.bf.table.dto.request.TableStatusUpdateRequest;
import com.bf.table.dto.request.UpdateTablePositionsRequest;
import com.bf.table.dto.request.UpdateTableRequest;
import com.bf.table.dto.response.AreaResponse;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.dto.response.TableLockResponse;
import com.bf.table.dto.response.TableOverviewResponse;
import com.bf.table.dto.response.TableQrResponse;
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
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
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

        List<DiningTableResponse> allTables = areas.stream()
                .filter(a -> a.tables() != null)
                .flatMap(a -> a.tables().stream())
                .toList();

        long totalTables = allTables.size();
        long availableCount = allTables.stream().filter(t -> t.status() == TableStatus.AVAILABLE).count();
        long occupiedCount = allTables.stream().filter(t -> t.status() == TableStatus.OCCUPIED).count();
        long billingCount = allTables.stream().filter(t -> t.status() == TableStatus.BILLING).count();
        long reservedCount = allTables.stream().filter(t -> t.status() == TableStatus.RESERVED).count();

        UUID tenantId = TenantContextHolder.getTenantId();

        return new TableOverviewResponse(
                tenantId,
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
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found with ID: " + tableId));
        return toEnhancedTableResponse(table);
    }

    @Override
    @Transactional
    public DiningTableResponse createTable(CreateTableRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);

        Area area = areaRepository.findByIdAndBranchId(request.areaId(), effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Area does not exist in this branch: " + request.areaId()));

        if (diningTableRepository.existsByBranchIdAndTableCode(effectiveBranchId, request.tableCode())) {
            throw new DuplicateResourceException("Table code '" + request.tableCode() + "' already exists in this branch");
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
    public DiningTableResponse updateTable(UUID tableId, UpdateTableRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found with ID: " + tableId));

        if (request.areaId() != null && !request.areaId().equals(table.getArea().getId())) {
            Area newArea = areaRepository.findByIdAndBranchId(request.areaId(), effectiveBranchId)
                    .orElseThrow(() -> new ResourceNotFoundException("New area does not exist in this branch: " + request.areaId()));
            table.setArea(newArea);
        }

        if (request.tableName() != null && !request.tableName().isBlank()) {
            table.setTableName(request.tableName().trim());
        }
        if (request.capacity() != null) {
            table.setCapacity(request.capacity());
        }
        if (request.posX() != null) {
            table.setPosX(request.posX());
        }
        if (request.posY() != null) {
            table.setPosY(request.posY());
        }
        if (request.isActive() != null) {
            table.setActive(request.isActive());
        }

        DiningTable savedTable = diningTableRepository.save(table);
        log.info("Updated table '{}' ({}) for branch {}", savedTable.getTableName(), savedTable.getTableCode(), effectiveBranchId);

        DiningTableResponse response = toEnhancedTableResponse(savedTable);
        tableRealtimePublisher.broadcastTableChange(savedTable.getTenantId(), savedTable.getBranchId(), response);

        return response;
    }

    @Override
    @Transactional
    public void deleteTable(UUID tableId, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found with ID: " + tableId));

        // Ràng buộc AC của US-26: Không xóa bàn đang có khách
        if (table.getStatus() != TableStatus.AVAILABLE) {
            throw new BadRequestException("Cannot delete or deactivate table currently in service (Current status: " + table.getStatus() + ")");
        }

        // Bàn đã phát sinh giao dịch hoặc đã sử dụng -> soft delete (ẩn)
        table.setActive(false);
        DiningTable savedTable = diningTableRepository.save(table);
        log.info("Deactivated table '{}' ({}) for branch {}", savedTable.getTableName(), savedTable.getTableCode(), effectiveBranchId);

        DiningTableResponse response = toEnhancedTableResponse(savedTable);
        tableRealtimePublisher.broadcastTableChange(savedTable.getTenantId(), savedTable.getBranchId(), response);
    }

    @Override
    @Transactional
    public List<DiningTableResponse> updateTablePositions(UpdateTablePositionsRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        List<DiningTableResponse> updatedList = new ArrayList<>();

        for (TablePositionItem item : request.positions()) {
            DiningTable table = diningTableRepository.findByIdAndBranchId(item.tableId(), effectiveBranchId)
                    .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + item.tableId()));

            table.setPosX(item.posX());
            table.setPosY(item.posY());
            DiningTable savedTable = diningTableRepository.save(table);

            DiningTableResponse res = toEnhancedTableResponse(savedTable);
            tableRealtimePublisher.broadcastTableChange(savedTable.getTenantId(), savedTable.getBranchId(), res);
            updatedList.add(res);
        }

        log.info("Batch updated layout positions for {} table(s) in branch {}", updatedList.size(), effectiveBranchId);
        return updatedList;
    }

    @Override
    @Transactional
    public DiningTableResponse updateTableStatus(UUID tableId, TableStatusUpdateRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found with ID: " + tableId));

        return applyTableStatusAndBroadcast(
                table,
                request.status(),
                null,
                null,
                null,
                null,
                "MANUAL STATUS UPDATE",
                effectiveBranchId
        );
    }

    @Override
    @Transactional
    public DiningTableResponse syncTableFromOrder(UUID tableId, InternalTableSyncRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found with ID: " + tableId));

        return applyTableStatusAndBroadcast(
                table,
                request.status(),
                request.orderId(),
                request.orderCode(),
                request.currentAmount(),
                request.occupiedAt(),
                "INTERNAL ORDER SYNC",
                effectiveBranchId
        );
    }

    private DiningTableResponse applyTableStatusAndBroadcast(DiningTable table,
                                                            TableStatus newStatus,
                                                            UUID orderId,
                                                            String orderCode,
                                                            BigDecimal currentAmount,
                                                            Instant occupiedAt,
                                                            String actionSource,
                                                            UUID effectiveBranchId) {
        table.setStatus(newStatus);

        if (newStatus == TableStatus.AVAILABLE) {
            table.setCurrentOrderId(null);
            table.setCurrentOrderCode(null);
            table.setCurrentAmount(BigDecimal.ZERO);
            table.setOccupiedAt(null);
        } else {
            if (orderId != null) {
                table.setCurrentOrderId(orderId);
            }
            if (orderCode != null) {
                table.setCurrentOrderCode(orderCode);
            }
            if (currentAmount != null) {
                table.setCurrentAmount(currentAmount);
            }
            if (occupiedAt != null) {
                table.setOccupiedAt(occupiedAt);
            } else if (table.getOccupiedAt() == null && newStatus == TableStatus.OCCUPIED) {
                table.setOccupiedAt(Instant.now());
            }
        }

        DiningTable updatedTable = diningTableRepository.save(table);
        log.info("[{}] Updated table '{}' ({}) status to {} (branch: {}, orderId: {}, amount: {})",
                actionSource, updatedTable.getTableName(), updatedTable.getTableCode(), newStatus,
                effectiveBranchId, updatedTable.getCurrentOrderId(), updatedTable.getCurrentAmount());

        DiningTableResponse response = toEnhancedTableResponse(updatedTable);
        tableRealtimePublisher.broadcastTableChange(updatedTable.getTenantId(), updatedTable.getBranchId(), response);

        return response;
    }

    @Override
    public TableLockResponse lockTable(UUID tableId, TableLockRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + tableId));

        return tableLockService.acquireLock(tableId, request.lockedBy(), table.getTenantId(), effectiveBranchId);
    }

    @Override
    public void unlockTable(UUID tableId, String lockedBy, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + tableId));

        tableLockService.releaseLock(tableId, lockedBy, table.getTenantId(), effectiveBranchId);
    }

    @Override
    @Transactional(readOnly = true)
    public TableQrResponse getTableQr(UUID tableId, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + tableId));

        String qrUrl = String.format("https://order.bf.internal/tenants/%s/branches/%s/tables/%s",
                table.getTenantId(), table.getBranchId(), table.getTableCode());
        String qrPayload = String.format("{\"tenantId\":\"%s\",\"branchId\":\"%s\",\"tableId\":\"%s\",\"tableCode\":\"%s\"}",
                table.getTenantId(), table.getBranchId(), table.getId(), table.getTableCode());

        return new TableQrResponse(table.getId(), table.getTenantId(), table.getBranchId(), table.getTableCode(), table.getTableName(), qrUrl, qrPayload);
    }

    private DiningTableResponse toEnhancedTableResponse(DiningTable table) {
        java.util.Optional<String> lockHolder = tableLockService.getLockHolder(table.getId(), table.getTenantId(), table.getBranchId());
        return tableMapper.toTableResponse(table, lockHolder.isPresent(), lockHolder.orElse(null));
    }

    private UUID resolveBranchId(UUID paramBranchId) {
        UUID contextBranchId = TenantContextHolder.getBranchId();

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        boolean isTenantAdmin = auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> a.getAuthority().equals("ROLE_OWNER")
                        || a.getAuthority().equals("ROLE_SUPER_ADMIN")
                        || a.getAuthority().equals("ROLE_ADMIN"));

        // If not a tenant-level admin and branch context exists, enforce that user cannot switch to another branch
        if (!isTenantAdmin && contextBranchId != null) {
            if (paramBranchId != null && !paramBranchId.equals(contextBranchId)) {
                log.warn("[SECURITY VIOLATION] Unauthorized cross-branch access attempt! User branch: {}, Requested branch: {}",
                        contextBranchId, paramBranchId);
                throw new AccessDeniedException("Access denied: You do not have permission to access data from another branch");
            }
            return contextBranchId;
        }

        // For tenant-level admin or callers with null contextBranchId
        if (paramBranchId != null) {
            return paramBranchId;
        }
        if (contextBranchId != null) {
            return contextBranchId;
        }
        throw new BadRequestException("Missing branch information (branchId or X-Branch-Id header)");
    }
}
