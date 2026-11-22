package com.bf.kitchen.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.security.BranchSecurityResolver;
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
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);

        // Clear existing assignments for this staff in this branch
        staffPrepAreaAssignmentRepository.deleteByBranchIdAndUserId(effectiveBranchId, request.userId());
        staffPrepAreaAssignmentRepository.flush();

        List<UUID> distinctAreaIds = request.prepAreaIds() != null
                ? request.prepAreaIds().stream().distinct().toList()
                : List.of();

        List<StaffPrepAreaAssignment> assignments = new ArrayList<>();
        if (!distinctAreaIds.isEmpty()) {
            List<PrepArea> prepAreas = prepAreaRepository.findByBranchIdAndIdIn(effectiveBranchId, distinctAreaIds);
            if (prepAreas.size() != distinctAreaIds.size()) {
                throw new ResourceNotFoundException("One or more prep areas not found or belong to another branch");
            }

            for (PrepArea prepArea : prepAreas) {
                StaffPrepAreaAssignment assignment = StaffPrepAreaAssignment.builder()
                        .branchId(effectiveBranchId)
                        .userId(request.userId())
                        .prepArea(prepArea)
                        .build();
                assignments.add(assignment);
            }
        }

        List<StaffPrepAreaAssignment> savedAssignments = staffPrepAreaAssignmentRepository.saveAllAndFlush(assignments);

        log.info("Assigned user {} to {} prep area(s) in branch {}",
                request.userId(), savedAssignments.size(), effectiveBranchId);

        return staffAssignmentMapper.toResponseList(savedAssignments);
    }

    @Override
    @Transactional(readOnly = true)
    public List<StaffAssignmentResponse> getAssignmentsByStaff(UUID userId, UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        List<StaffPrepAreaAssignment> assignments = staffPrepAreaAssignmentRepository
                .findByBranchIdAndUserId(effectiveBranchId, userId);
        return staffAssignmentMapper.toResponseList(assignments);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PrepAreaResponse> getMyStations(UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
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
}
