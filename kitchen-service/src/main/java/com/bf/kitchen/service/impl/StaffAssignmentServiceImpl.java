package com.bf.kitchen.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.dto.request.AssignStaffRequest;
import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.dto.response.StaffAssignmentResponse;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.StaffPrepAreaAssignment;
import com.bf.kitchen.mapper.PrepAreaMapper;
import com.bf.kitchen.mapper.StaffAssignmentMapper;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import com.bf.kitchen.service.StaffAssignmentService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
public class StaffAssignmentServiceImpl implements StaffAssignmentService {

    private final StaffPrepAreaAssignmentRepository staffPrepAreaAssignmentRepository;
    private final PrepAreaRepository prepAreaRepository;
    private final StaffAssignmentMapper staffAssignmentMapper;
    private final PrepAreaMapper prepAreaMapper;

    @Override
    @Transactional
    public List<StaffAssignmentResponse> assignStaff(AssignStaffRequest request, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);

        // Clear existing assignments for this staff in this branch
        staffPrepAreaAssignmentRepository.deleteByBranchIdAndUserId(effectiveBranchId, request.userId());

        List<StaffPrepAreaAssignment> assignments = new ArrayList<>();
        for (UUID prepAreaId : request.prepAreaIds()) {
            PrepArea prepArea = prepAreaRepository.findByIdAndBranchId(prepAreaId, effectiveBranchId)
                    .orElseThrow(() -> new ResourceNotFoundException("Prep area not found with ID: " + prepAreaId));

            StaffPrepAreaAssignment assignment = StaffPrepAreaAssignment.builder()
                    .branchId(effectiveBranchId)
                    .userId(request.userId())
                    .prepArea(prepArea)
                    .build();
            assignments.add(staffPrepAreaAssignmentRepository.save(assignment));
        }

        log.info("Assigned user {} to {} prep area(s) in branch {}",
                request.userId(), assignments.size(), effectiveBranchId);

        return staffAssignmentMapper.toResponseList(assignments);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffAssignmentResponse> getAssignmentsByStaff(UUID userId, UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        List<StaffPrepAreaAssignment> assignments = staffPrepAreaAssignmentRepository
                .findByBranchIdAndUserId(effectiveBranchId, userId);
        return staffAssignmentMapper.toResponseList(assignments);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PrepAreaResponse> getMyStations(UUID branchId) {
        UUID effectiveBranchId = resolveBranchId(branchId);
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication == null || authentication.getName() == null) {
            throw new BadRequestException("No authenticated user found in security context");
        }

        boolean isManagerOrOwner = authentication.getAuthorities().stream()
                .map(GrantedAuthority::getAuthority)
                .anyMatch(role -> role.equals("ROLE_OWNER") || role.equals("ROLE_MANAGER")
                        || role.equals("OWNER") || role.equals("MANAGER") || role.equals("ROLE_ADMIN"));

        // Owners and Managers have access to all prep areas in the branch
        if (isManagerOrOwner) {
            List<PrepArea> allAreas = prepAreaRepository.findByBranchIdAndIsActiveTrueOrderBySortOrderAsc(effectiveBranchId);
            return prepAreaMapper.toResponseList(allAreas);
        }

        // KITCHEN staff only see their assigned stations
        UUID currentUserId;
        try {
            currentUserId = UUID.fromString(authentication.getName());
        } catch (IllegalArgumentException ex) {
            log.warn("Authenticated user principal is not a valid UUID: {}", authentication.getName());
            return List.of();
        }

        List<StaffPrepAreaAssignment> assignments = staffPrepAreaAssignmentRepository
                .findByBranchIdAndUserId(effectiveBranchId, currentUserId);

        List<PrepArea> assignedAreas = assignments.stream()
                .map(StaffPrepAreaAssignment::getPrepArea)
                .filter(PrepArea::isActive)
                .distinct()
                .toList();

        return prepAreaMapper.toResponseList(assignedAreas);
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
