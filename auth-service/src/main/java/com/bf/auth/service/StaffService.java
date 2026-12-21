package com.bf.auth.service;

import com.bf.auth.dto.request.AssignStaffBranchRequest;
import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffControl;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.dto.response.StaffUnlockResponse;

import java.util.List;
import java.util.UUID;

public interface StaffService {

    record StaffDisplay(UUID userId, String fullName) {}

    record CurrentBranch(UUID branchId, String name) {}

    CurrentBranch currentBranch();

    List<StaffDisplay> branchNames();

    List<StaffResponse> listStaffs();

    StaffResponse createStaff(CreateStaffRequest request);

    StaffResponse assignBranch(UUID staffId, AssignStaffBranchRequest request);

    StaffLoginResponse loginStaff(StaffLoginRequest request);

    void control(UUID staffId, StaffControl input);

    StaffUnlockResponse unlockLogin(UUID staffId);
}
