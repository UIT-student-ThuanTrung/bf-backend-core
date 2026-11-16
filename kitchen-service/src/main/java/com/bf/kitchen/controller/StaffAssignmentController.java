package com.bf.kitchen.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.kitchen.dto.request.AssignStaffRequest;
import com.bf.kitchen.dto.response.StaffAssignmentResponse;
import com.bf.kitchen.service.StaffAssignmentService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/kitchen/staff-assignments")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Kitchen Staff Assignment", description = "APIs for assigning KITCHEN staff to preparation areas (QĐ-11)")
public class StaffAssignmentController {

    private final StaffAssignmentService staffAssignmentService;

    @Operation(summary = "Assign staff to prep areas", description = "Owner or Manager assigns a KITCHEN staff member to one or more prep areas.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<StaffAssignmentResponse>>> assignStaff(
            @Valid @RequestBody AssignStaffRequest request,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<StaffAssignmentResponse> response = staffAssignmentService.assignStaff(request, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Staff assigned to prep areas successfully"));
    }

    @Operation(summary = "Get staff assignments", description = "Retrieves all prep areas assigned to a specific staff member.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @GetMapping(value = "/{userId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<StaffAssignmentResponse>>> getAssignmentsByStaff(
            @PathVariable("userId") UUID userId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        List<StaffAssignmentResponse> response = staffAssignmentService.getAssignmentsByStaff(userId, branchId);
        return ResponseEntity.ok(ApiResponse.success(response, "Staff assignments retrieved successfully"));
    }
}
