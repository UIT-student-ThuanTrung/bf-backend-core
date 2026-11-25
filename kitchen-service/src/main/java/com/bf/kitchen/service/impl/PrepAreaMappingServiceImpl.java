package com.bf.kitchen.service.impl;

import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.security.OrderRoutingSecurityConfig;
import org.springframework.security.core.context.SecurityContextHolder;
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
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        prepAreaRepository.findByIdAndBranchId(prepAreaId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + prepAreaId));

        List<PrepAreaProductMapping> mappings = prepAreaProductMappingRepository
                .findByBranchIdAndPrepAreaId(effectiveBranchId, prepAreaId);
        return prepAreaMappingMapper.toResponseList(mappings);
    }

    @Override
    @Transactional
    public List<PrepAreaMappingResponse> assignMappings(UUID prepAreaId, AssignMappingRequest request, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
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
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        prepAreaRepository.findByIdAndBranchId(prepAreaId, effectiveBranchId)
                .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + prepAreaId));

        prepAreaProductMappingRepository.deleteByBranchIdAndId(effectiveBranchId, mappingId);
        log.info("Deleted prep area mapping {} from area {} in branch {}", mappingId, prepAreaId, effectiveBranchId);
    }

    @Override
    @Transactional(readOnly = true)
    public PrepArea resolvePrepArea(UUID branchId, UUID productId, UUID categoryId) {
        return resolveRoute(branchId, productId, categoryId).area();
    }

    public record ResolvedRoute(PrepArea area, String matchedBy) {}

    @Transactional(readOnly = true)
    public ResolvedRoute resolveRoute(UUID branchId, UUID productId, UUID categoryId) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        boolean service = authentication != null && authentication.getPrincipal() instanceof OrderRoutingSecurityConfig.ServicePrincipal;
        UUID effectiveBranchId;
        if (service) {
            var who = OrderRoutingSecurityConfig.require("KITCHEN_ROUTE_RESOLVE");
            if (!who.branchId().equals(branchId)) throw new RoutingFailure("SERVICE_SCOPE_FORBIDDEN");
            effectiveBranchId = who.branchId();
        } else {
            effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        }
        UUID tenant = TenantContextHolder.requireTenantId();
        var mappings = prepAreaProductMappingRepository.findScopedMappings(tenant, effectiveBranchId);
        var productMatches = mappings.stream().filter(mapping -> mapping.getTargetType() == PrepTargetType.PRODUCT
                && productId != null && productId.equals(mapping.getTargetId()) && mapping.getPrepArea().isActive()).toList();
        if (productMatches.size() > 1) throw new RoutingFailure("ROUTING_AMBIGUOUS");
        if (!productMatches.isEmpty()) return new ResolvedRoute(productMatches.getFirst().getPrepArea(), "PRODUCT");
        var categoryMatches = mappings.stream().filter(mapping -> mapping.getTargetType() == PrepTargetType.CATEGORY
                && categoryId != null && categoryId.equals(mapping.getTargetId()) && mapping.getPrepArea().isActive()).toList();
        if (categoryMatches.size() > 1) throw new RoutingFailure("ROUTING_AMBIGUOUS");
        if (!categoryMatches.isEmpty()) return new ResolvedRoute(categoryMatches.getFirst().getPrepArea(), "CATEGORY");
        var defaults = prepAreaRepository.findByTenantIdAndBranchIdAndIsActiveTrue(tenant, effectiveBranchId).stream()
                .filter(PrepArea::isDefault).toList();
        if (defaults.size() > 1) throw new RoutingFailure("ROUTING_AMBIGUOUS");
        if (defaults.isEmpty()) throw new RoutingFailure("ROUTING_NOT_CONFIGURED");
        return new ResolvedRoute(defaults.getFirst(), "DEFAULT");
    }

    public static final class RoutingFailure extends RuntimeException {
        public RoutingFailure(String code) { super(code); }
    }

}
