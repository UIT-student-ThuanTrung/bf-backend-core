package com.bf.table.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.dto.request.CreateAreaRequest;
import com.bf.table.dto.request.UpdateAreaRequest;
import com.bf.table.dto.response.AreaResponse;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.entity.Area;
import com.bf.table.entity.DiningTable;
import com.bf.table.entity.enums.TableStatus;
import com.bf.table.mapper.TableMapper;
import com.bf.table.repository.AreaRepository;
import com.bf.table.repository.DiningTableRepository;
import com.bf.table.service.AreaService;
import com.bf.table.service.TableLockService;
import com.bf.table.service.TableRealtimePublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AreaServiceImpl implements AreaService {

    private final AreaRepository areaRepository;
    private final DiningTableRepository diningTableRepository;
    private final TableMapper tableMapper;
    private final TableLockService tableLockService;
    private final TableRealtimePublisher tableRealtimePublisher;

    @Override
    @Transactional(readOnly = true)
    public List<AreaResponse> getAreas(UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        List<Area> areas = areaRepository.findByBranchIdAndIsActiveTrueOrderBySortOrderAsc(effectiveBranchId);

        return areas.stream().map(area -> {
            List<DiningTable> tables = diningTableRepository.findByBranchIdAndAreaIdAndIsActiveTrue(effectiveBranchId, area.getId());
            List<DiningTableResponse> tableResponses = tables.stream().map(table -> {
                DiningTableResponse base = tableMapper.toTableResponse(table);
                java.util.Optional<String> lockHolder = tableLockService.getLockHolder(table.getId(), table.getTenantId(), table.getBranchId());
                if (lockHolder.isPresent()) {
                    return new DiningTableResponse(
                            base.id(),
                            base.tenantId(),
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
            }).toList();

            long totalCount = tables.size();
            long availableCount = tables.stream()
                    .filter(t -> t.getStatus() == TableStatus.AVAILABLE)
                    .count();

            return new AreaResponse(
                    area.getId(),
                    area.getTenantId(),
                    area.getBranchId(),
                    area.getAreaCode(),
                    area.getAreaName(),
                    area.getSortOrder(),
                    availableCount,
                    totalCount,
                    tableResponses
            );
        }).toList();
    }

    @Override
    @Transactional
    public AreaResponse createArea(CreateAreaRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);

        if (areaRepository.existsByBranchIdAndAreaCode(effectiveBranchId, request.areaCode())) {
            throw new DuplicateResourceException("Area code '" + request.areaCode() + "' already exists in this branch");
        }

        Area area = Area.builder()
                .branchId(effectiveBranchId)
                .areaCode(request.areaCode().trim().toUpperCase())
                .areaName(request.areaName().trim())
                .sortOrder(request.sortOrder() != null ? request.sortOrder() : 0)
                .isActive(true)
                .build();

        Area savedArea = areaRepository.save(area);
        log.info("Created area '{}' ({}) for branch {}", savedArea.getAreaName(), savedArea.getAreaCode(), effectiveBranchId);

        return new AreaResponse(
                savedArea.getId(),
                savedArea.getTenantId(),
                savedArea.getBranchId(),
                savedArea.getAreaCode(),
                savedArea.getAreaName(),
                savedArea.getSortOrder(),
                0L,
                0L,
                List.of()
        );
    }

    @Override
    @Transactional
    public AreaResponse updateArea(UUID areaId, UpdateAreaRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        Area area = areaRepository.findByIdAndBranchId(areaId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Area not found: " + areaId));

        if (request.areaName() != null && !request.areaName().isBlank()) {
            area.setAreaName(request.areaName().trim());
        }
        if (request.sortOrder() != null) {
            area.setSortOrder(request.sortOrder());
        }
        if (request.isActive() != null) {
            area.setActive(request.isActive());
        }

        Area updated = areaRepository.save(area);
        log.info("Updated area '{}' ({}) in branch {}", updated.getAreaName(), updated.getAreaCode(), effectiveBranchId);

        return new AreaResponse(
                updated.getId(),
                updated.getTenantId(),
                updated.getBranchId(),
                updated.getAreaCode(),
                updated.getAreaName(),
                updated.getSortOrder(),
                0L,
                0L,
                List.of()
        );
    }

    @Override
    @Transactional
    public void deleteArea(UUID areaId, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        Area area = areaRepository.findByIdAndBranchId(areaId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Area not found: " + areaId));

        boolean hasOccupiedTables = diningTableRepository.existsByBranchIdAndAreaIdAndStatusNotAndIsActiveTrue(
                effectiveBranchId, areaId, TableStatus.AVAILABLE);
        if (hasOccupiedTables) {
            throw new BadRequestException("Cannot delete area containing tables currently occupied or in service");
        }

        // Soft delete area
        area.setActive(false);
        areaRepository.save(area);

        // Soft delete all tables in this area
        List<DiningTable> tables = diningTableRepository.findByBranchIdAndAreaId(effectiveBranchId, areaId);
        for (DiningTable table : tables) {
            table.setActive(false);
            DiningTableResponse response = tableMapper.toTableResponse(table);
            tableRealtimePublisher.broadcastTableChange(table.getTenantId(), table.getBranchId(), response);
        }
        diningTableRepository.saveAll(tables);

        log.info("Deactivated area '{}' ({}) and {} table(s) in branch {}", area.getAreaName(), area.getAreaCode(), tables.size(), effectiveBranchId);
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
