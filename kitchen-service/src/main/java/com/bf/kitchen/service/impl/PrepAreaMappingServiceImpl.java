package com.bf.kitchen.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.dto.request.AssignMappingRequest;
import com.bf.kitchen.dto.response.PrepAreaMappingResponse;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.PrepAreaProductMapping;
import com.bf.kitchen.entity.enums.PrepTargetType;
import com.bf.kitchen.mapper.PrepAreaMappingMapper;
import com.bf.kitchen.repository.PrepAreaProductMappingRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.PrepAreaMappingService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class PrepAreaMappingServiceImpl implements PrepAreaMappingService {

    private final PrepAreaRepository prepAreaRepository;
    private final PrepAreaProductMappingRepository prepAreaProductMappingRepository;
    private final PrepAreaMappingMapper prepAreaMappingMapper;

    @Override
    @Transactional(readOnly = true)
    public List<PrepAreaMappingResponse> getMappings(UUID prepAreaId, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        prepAreaRepository.findByIdAndBranchId(prepAreaId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + prepAreaId));

        List<PrepAreaProductMapping> mappings = prepAreaProductMappingRepository
                .findByBranchIdAndPrepAreaId(effectiveBranchId, prepAreaId);
        return prepAreaMappingMapper.toResponseList(mappings);
    }

    @Override
    @Transactional
    public List<PrepAreaMappingResponse> assignMappings(UUID prepAreaId, AssignMappingRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        PrepArea prepArea = prepAreaRepository.findByIdAndBranchId(prepAreaId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + prepAreaId));

        int effectivePriority = request.priority() != null ? request.priority()
                : (request.targetType() == PrepTargetType.PRODUCT ? 10 : 5);

        List<PrepAreaProductMapping> resultList = new ArrayList<>();

        for (UUID targetId : request.targetIds()) {
            Optional<PrepAreaProductMapping> existingOpt = prepAreaProductMappingRepository
                    .findByBranchIdAndTargetTypeAndTargetId(effectiveBranchId, request.targetType(), targetId);

            PrepAreaProductMapping mapping;
            if (existingOpt.isPresent()) {
                mapping = existingOpt.get();
                mapping.setPrepArea(prepArea);
                mapping.setPriority(effectivePriority);
            } else {
                mapping = PrepAreaProductMapping.builder()
                        .branchId(effectiveBranchId)
                        .prepArea(prepArea)
                        .targetType(request.targetType())
                        .targetId(targetId)
                        .priority(effectivePriority)
                        .build();
            }

            PrepAreaProductMapping saved = prepAreaProductMappingRepository.save(mapping);
            resultList.add(saved);
        }

        log.info("Assigned {} {} mapping(s) to prep area '{}' ({}) in branch {}",
                resultList.size(), request.targetType(), prepArea.getAreaName(), prepArea.getAreaCode(), effectiveBranchId);

        return prepAreaMappingMapper.toResponseList(resultList);
    }

    @Override
    @Transactional
    public void deleteMapping(UUID prepAreaId, UUID mappingId, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        prepAreaRepository.findByIdAndBranchId(prepAreaId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + prepAreaId));

        prepAreaProductMappingRepository.deleteByBranchIdAndId(effectiveBranchId, mappingId);
        log.info("Deleted prep area mapping {} from area {} in branch {}", mappingId, prepAreaId, effectiveBranchId);
    }

    @Override
    @Transactional(readOnly = true)
    public PrepArea resolvePrepArea(UUID branchId, UUID productId, UUID categoryId) {
        UUID effectiveBranchId = resolveBranchId(branchId);

        // Priority 1: Match by Product ID
        if (productId != null) {
            Optional<PrepAreaProductMapping> productMapping = prepAreaProductMappingRepository
                    .findByBranchIdAndTargetTypeAndTargetId(effectiveBranchId, PrepTargetType.PRODUCT, productId);
            if (productMapping.isPresent() && productMapping.get().getPrepArea().isActive()) {
                return productMapping.get().getPrepArea();
            }
        }

        // Priority 2: Match by Category ID
        if (categoryId != null) {
            Optional<PrepAreaProductMapping> categoryMapping = prepAreaProductMappingRepository
                    .findByBranchIdAndTargetTypeAndTargetId(effectiveBranchId, PrepTargetType.CATEGORY, categoryId);
            if (categoryMapping.isPresent() && categoryMapping.get().getPrepArea().isActive()) {
                return categoryMapping.get().getPrepArea();
            }
        }

        // Priority 3: Fallback to Default Prep Area
        Optional<PrepArea> defaultArea = prepAreaRepository
                .findByBranchIdAndIsDefaultTrueAndIsActiveTrue(effectiveBranchId);
        if (defaultArea.isPresent()) {
            return defaultArea.get();
        }

        // Priority 4: Fallback to any active prep area
        return prepAreaRepository.findByBranchIdAndIsActiveTrue(effectiveBranchId).stream()
                .findFirst()
                .orElseThrow(() -> new ResourceNotFoundException(
                        "No active preparation area configured for branch: " + effectiveBranchId));
    }

    private UUID resolveBranchId(UUID branchId) {
        if (branchId != null) {
            return branchId;
        }
        UUID contextBranchId = TenantContextHolder.getBranchId();
        if (contextBranchId != null) {
            return contextBranchId;
        }
        throw new BadRequestException("Missing branch information (branchId or X-Branch-Id header)");
    }
}
