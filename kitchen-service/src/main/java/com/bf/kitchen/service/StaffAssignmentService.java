package com.bf.kitchen.service;

import com.bf.kitchen.dto.request.AssignStaffRequest;
import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.dto.response.StaffAssignmentResponse;

import java.util.List;
import java.util.UUID;

public interface StaffAssignmentService {

    List<StaffAssignmentResponse> assignStaff(AssignStaffRequest request, UUID branchId);

    List<StaffAssignmentResponse> getAssignmentsByStaff(UUID userId, UUID branchId);

    List<PrepAreaResponse> getMyStations(UUID branchId);
}
