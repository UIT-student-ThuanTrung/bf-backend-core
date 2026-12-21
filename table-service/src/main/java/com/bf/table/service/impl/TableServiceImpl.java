package com.bf.table.service.impl;

import com.bf.table.dto.response.DurableAck;
import com.bf.table.dto.response.TableAuthority;
import com.bf.table.dto.request.TableEventRequest;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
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
import com.bf.table.entity.enums.TableShape;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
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

    @Autowired(required = false)
    private TableCodeGenerator codeGenerator;

    @Override
    @Transactional(readOnly = true)
    public TableOverviewResponse getOverview(UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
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
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found with ID: " + tableId));
        return toEnhancedTableResponse(table);
    }

    @Override
    @Transactional
    public DiningTableResponse createTable(CreateTableRequest request, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);

        Area area = areaRepository.findByIdAndBranchId(request.areaId(), effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Area does not exist in this branch: " + request.areaId()));

        String normalizedCode;
        if (request.tableCode() == null || request.tableCode().isBlank()) {
            normalizedCode = codeGenerator != null
                    ? codeGenerator.nextUniqueCode(effectiveBranchId, "TABLE", "TB", 2,
                            code -> diningTableRepository.existsByBranchIdAndTableCode(effectiveBranchId, code))
                    : "TB-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        } else {
            normalizedCode = request.tableCode().trim().toUpperCase();
            if (diningTableRepository.existsByBranchIdAndTableCode(effectiveBranchId, normalizedCode)) {
                throw new DuplicateResourceException("Table code '" + normalizedCode + "' already exists in this branch");
            }
        }

        DiningTable table = DiningTable.builder()
                .branchId(effectiveBranchId)
                .area(area)
                .tableCode(normalizedCode)
                .tableName(request.tableName().trim())
                .capacity(request.capacity() != null ? request.capacity() : 4)
                .posX(request.posX() != null ? request.posX() : 0)
                .posY(request.posY() != null ? request.posY() : 0)
                .shape(request.shape() != null ? request.shape() : TableShape.SQUARE)
                .rotation(normalizeRotation(request.rotation()))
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
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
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
        if (request.shape() != null) {
            table.setShape(request.shape());
        }
        if (request.rotation() != null) {
            table.setRotation(normalizeRotation(request.rotation()));
        }
        if (request.isActive() != null) {
            table.setActive(request.isActive());
        }

        DiningTable savedTable = diningTableRepository.save(table);
        log.info("Updated table '{}' ({}) for branch {}", savedTable.getTableName(), savedTable.getTableCode(), effectiveBranchId);

        DiningTableResponse response = toEnhancedTableResponse(savedTable);
        tableRealtimePublisher.broadcastTableChange(response);

        return response;
    }

    @Override
    @Transactional
    public void deleteTable(UUID tableId, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found with ID: " + tableId));

        // Ràng buộc AC của US-26: Không xóa bàn đang có khách
        if (table.getStatus() != TableStatus.AVAILABLE) {
            throw new BadRequestException("Cannot delete or deactivate table currently in service (Current status: "
                    + table.getStatus() + ")");
        }

        // Bàn đã phát sinh giao dịch hoặc đã sử dụng -> soft delete (ẩn)
        table.setActive(false);
        DiningTable savedTable = diningTableRepository.save(table);
        log.info("Deactivated table '{}' ({}) for branch {}", savedTable.getTableName(), savedTable.getTableCode(), effectiveBranchId);

        DiningTableResponse response = toEnhancedTableResponse(savedTable);
        tableRealtimePublisher.broadcastTableChange(response);
    }

    @Override
    @Transactional
    public List<DiningTableResponse> updateTablePositions(UpdateTablePositionsRequest request, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        List<DiningTableResponse> updatedList = new ArrayList<>();

        for (TablePositionItem item : request.positions()) {
            DiningTable table = diningTableRepository.findByIdAndBranchId(item.tableId(), effectiveBranchId)
                    .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + item.tableId()));

            table.setPosX(item.posX());
            table.setPosY(item.posY());
            if (item.capacity() != null) {
                if (item.capacity() < 1) {
                    throw new BadRequestException("Table capacity must be at least 1");
                }
                if (item.capacity() < table.getCapacity() && table.getStatus() != TableStatus.AVAILABLE) {
                    throw new BadRequestException(
                            "Cannot reduce chairs on table '" + table.getTableName()
                                    + "' while status is " + table.getStatus()
                    );
                }
                table.setCapacity(item.capacity());
            }
            if (item.shape() != null) {
                table.setShape(item.shape());
            }
            if (item.rotation() != null) {
                table.setRotation(normalizeRotation(item.rotation()));
            }
            DiningTable savedTable = diningTableRepository.save(table);

            DiningTableResponse res = toEnhancedTableResponse(savedTable);
            tableRealtimePublisher.broadcastTableChange(res);
            updatedList.add(res);
        }

        log.info("Batch updated layout positions for {} table(s) in branch {}", updatedList.size(), effectiveBranchId);
        return updatedList;
    }

    @Override
    @Transactional
    public DiningTableResponse updateTableStatus(UUID tableId, TableStatusUpdateRequest request, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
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
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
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
        tableRealtimePublisher.broadcastTableChange(response);

        return response;
    }

    private UUID verifiedLockActor() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        Set<String> roles = Set.of("ROLE_OWNER", "ROLE_MANAGER", "ROLE_CASHIER", "ROLE_WAITER");
        if (TenantContextHolder.getTenantId() == null || TenantContextHolder.getBranchId() == null
                || TenantContextHolder.isSystemScope() || authentication == null || !authentication.isAuthenticated()
                || authentication instanceof AnonymousAuthenticationToken
                || authentication.getAuthorities().stream().noneMatch(a -> roles.contains(a.getAuthority()))) {
            throw new AccessDeniedException("Verified user and tenant/branch required for table locks");
        }
        try {
            return UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException invalidActor) {
            throw new AccessDeniedException("Verified user UUID required");
        }
    }

    @Override
    public TableLockResponse lockTable(UUID tableId, TableLockRequest request, UUID branchId) {
        UUID actor = verifiedLockActor();
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndTenantIdAndBranchId(
                        tableId, TenantContextHolder.requireTenantId(), effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + tableId));
        // lockedBy stays on the wire for compatibility; it never establishes ownership.
        return tableLockService.acquireLock(tableId, actor.toString(), table.getTenantId(), effectiveBranchId);
    }

    @Override
    public void unlockTable(UUID tableId, String lockedBy, UUID branchId) {
        UUID actor = verifiedLockActor();
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndTenantIdAndBranchId(
                        tableId, TenantContextHolder.requireTenantId(), effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + tableId));
        tableLockService.releaseLock(tableId, actor.toString(), table.getTenantId(), effectiveBranchId);
    }

    @Override
    @Transactional(readOnly = true)
    public TableQrResponse getTableQr(UUID tableId, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + tableId));

        String qrUrl = String.format("https://order.bf.internal/tenants/%s/branches/%s/tables/%s",
                table.getTenantId(), table.getBranchId(), table.getTableCode());
        String qrPayload = String.format("{\"tenantId\":\"%s\",\"branchId\":\"%s\",\"tableId\":\"%s\",\"tableCode\":\"%s\"}",
                table.getTenantId(), table.getBranchId(), table.getId(), table.getTableCode());

        return new TableQrResponse(table.getId(), table.getTenantId(), table.getBranchId(), table.getTableCode(),
                table.getTableName(), qrUrl, qrPayload);
    }

    private DiningTableResponse toEnhancedTableResponse(DiningTable table) {
        Optional<String> lockHolder =
                tableLockService.getLockHolder(table.getId(), table.getTenantId(), table.getBranchId());
        return tableMapper.toTableResponse(table, lockHolder.isPresent(), lockHolder.orElse(null));
    }

    @Override
    @Transactional(readOnly = true)
    public TableAuthority verifyTable(UUID tableId, UUID tenantId, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(tableId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + tableId));
        return new TableAuthority(table.getId(), table.getTenantId(), table.getBranchId(), table.isActive(),
                table.getStatus().name(), table.getTableName());
    }

    @Override
    @Transactional
    public DurableAck receiveTableEvent(TableEventRequest request, UUID tenantId, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        DiningTable table = diningTableRepository.findByIdAndBranchId(request.tableId(), effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Dining table not found: " + request.tableId()));

        long currentEpoch = table.getClaimEpoch() != null ? table.getClaimEpoch() : 0L;
        int currentVersion = table.getOrderVersion() != null ? table.getOrderVersion() : 0;

        if (request.claimEpoch() > currentEpoch
                || (request.claimEpoch() == currentEpoch && request.orderVersion() >= currentVersion)) {
            table.setClaimEpoch(request.claimEpoch());
            table.setOrderVersion(request.orderVersion());
            TableStatus newStatus = TableStatus.valueOf(request.status());
            boolean sameClaim = request.claimEpoch() == currentEpoch
                    && Objects.equals(request.orderId(), table.getCurrentOrderId());
            if (newStatus != TableStatus.OCCUPIED || !sameClaim || table.getStatus() != TableStatus.BILLING) {
                table.setStatus(newStatus);
            }
            if (newStatus == TableStatus.OCCUPIED) {
                table.setCurrentOrderId(request.orderId());
                if (!sameClaim || table.getOccupiedAt() == null) {
                    table.setOccupiedAt(request.occurredAt());
                }
                if (request.currentAmount() != null) {
                    table.setCurrentAmount(request.currentAmount());
                } else if (!sameClaim) {
                    table.setCurrentAmount(BigDecimal.ZERO);
                }
            } else if (newStatus == TableStatus.AVAILABLE) {
                table.setCurrentOrderId(null);
                table.setCurrentOrderCode(null);
                table.setCurrentAmount(BigDecimal.ZERO);
                table.setOccupiedAt(null);
            }
            DiningTable saved = diningTableRepository.save(table);
            tableRealtimePublisher.broadcastTableChange(toEnhancedTableResponse(saved));
        } else {
            log.warn("[FENCE STALE] Ignored stale TableEvent eventId={} for tableId={}, "
                            + "current epoch={}, version={}, incoming epoch={}, version={}",
                    request.eventId(), table.getId(), currentEpoch, currentVersion,
                    request.claimEpoch(), request.orderVersion());
        }

        return new DurableAck(request.eventId(), true);
    }

    private int normalizeRotation(Integer rotation) {
        if (rotation == null) {
            return 0;
        }
        int normalized = rotation % 360;
        if (normalized < 0) {
            normalized += 360;
        }
        return normalized;
    }
}
