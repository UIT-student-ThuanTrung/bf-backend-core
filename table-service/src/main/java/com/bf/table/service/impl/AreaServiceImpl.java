package com.bf.table.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.dto.request.CreateAreaRequest;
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
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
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
            throw new DuplicateResourceException("Mã khu vực '" + request.areaCode() + "' đã tồn tại trong chi nhánh này");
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
