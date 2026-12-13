package com.bf.table.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.table.dto.request.CreateAreaRequest;
import com.bf.table.dto.request.UpdateAreaRequest;
import com.bf.table.dto.response.AreaResponse;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.entity.Area;
import com.bf.table.entity.DiningTable;
import com.bf.table.entity.enums.TableStatus;
import com.bf.table.mapper.AreaMapper;
import com.bf.table.mapper.TableMapper;
import com.bf.table.repository.AreaRepository;
import com.bf.table.repository.DiningTableRepository;
import com.bf.table.service.AreaService;
import com.bf.table.service.TableLockService;
import com.bf.table.service.TableRealtimePublisher;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class AreaServiceImpl implements AreaService {

    private final AreaRepository areaRepository;
    private final DiningTableRepository diningTableRepository;
    private final AreaMapper areaMapper;
    private final TableMapper tableMapper;
    private final TableLockService tableLockService;
    private final TableRealtimePublisher tableRealtimePublisher;

    @Autowired(required = false)
    private TableCodeGenerator codeGenerator;

    @Override
    @Transactional(readOnly = true)
    public List<AreaResponse> getAreas(UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        List<Area> areas = areaRepository.findByBranchIdAndIsActiveTrueOrderBySortOrderAsc(effectiveBranchId);

        return areas.stream().map(area -> {
            List<DiningTable> tables = diningTableRepository.findByBranchIdAndAreaIdAndIsActiveTrue(effectiveBranchId, area.getId());
            List<DiningTableResponse> tableResponses = tables.stream().map(table -> {
                Optional<String> lockHolder = tableLockService.getLockHolder(table.getId(), table.getTenantId(), table.getBranchId());
                return tableMapper.toTableResponse(table, lockHolder.isPresent(), lockHolder.orElse(null));
            }).toList();

            long totalCount = tables.size();
            long availableCount = tables.stream()
                    .filter(t -> t.getStatus() == TableStatus.AVAILABLE)
                    .count();

            return areaMapper.toResponse(area, availableCount, totalCount, tableResponses);
        }).toList();
    }

    @Override
    @Transactional
    public AreaResponse createArea(CreateAreaRequest request, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);

        String trimmedName = request.areaName().trim();
        if (areaRepository.existsByBranchIdAndAreaNameIgnoreCaseAndIsActiveTrue(effectiveBranchId, trimmedName)) {
            throw new DuplicateResourceException("Area name '" + trimmedName + "' already exists in this branch");
        }

        String normalizedCode;
        if (request.areaCode() == null || request.areaCode().isBlank()) {
            normalizedCode = codeGenerator != null
                    ? codeGenerator.nextUniqueCode(effectiveBranchId, "AREA", "KV", 2,
                            code -> areaRepository.existsByBranchIdAndAreaCode(effectiveBranchId, code))
                    : "KV-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        } else {
            normalizedCode = request.areaCode().trim().toUpperCase();
            if (areaRepository.existsByBranchIdAndAreaCode(effectiveBranchId, normalizedCode)) {
                throw new DuplicateResourceException("Area code '" + normalizedCode + "' already exists in this branch");
            }
        }

        Area area = Area.builder()
                .branchId(effectiveBranchId)
                .areaCode(normalizedCode)
                .areaName(trimmedName)
                .sortOrder(request.sortOrder() != null ? request.sortOrder() : 0)
                .isActive(true)
                .build();

        Area savedArea = areaRepository.save(area);
        log.info("Created area '{}' ({}) for branch {}", savedArea.getAreaName(), savedArea.getAreaCode(), effectiveBranchId);

        return areaMapper.toResponse(savedArea);
    }

    @Override
    @Transactional
    public AreaResponse updateArea(UUID areaId, UpdateAreaRequest request, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        Area area = areaRepository.findByIdAndBranchId(areaId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Area not found: " + areaId));

        if (request.areaName() != null && !request.areaName().isBlank()) {
            String trimmedName = request.areaName().trim();
            if (areaRepository.existsByBranchIdAndAreaNameIgnoreCaseAndIsActiveTrueAndIdNot(
                    effectiveBranchId, trimmedName, areaId)) {
                throw new DuplicateResourceException("Area name '" + trimmedName + "' already exists in this branch");
            }
            area.setAreaName(trimmedName);
        }
        if (request.sortOrder() != null) {
            area.setSortOrder(request.sortOrder());
        }
        if (request.isActive() != null) {
            area.setActive(request.isActive());
        }

        Area updated = areaRepository.save(area);
        log.info("Updated area '{}' ({}) in branch {}", updated.getAreaName(), updated.getAreaCode(), effectiveBranchId);

        return areaMapper.toResponse(updated);
    }

    @Override
    @Transactional
    public void deleteArea(UUID areaId, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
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
            tableRealtimePublisher.broadcastTableChange(response);
        }
        diningTableRepository.saveAll(tables);

        log.info(
                "Deactivated area '{}' ({}) and {} table(s) in branch {}",
                area.getAreaName(), area.getAreaCode(), tables.size(), effectiveBranchId);
    }
}
