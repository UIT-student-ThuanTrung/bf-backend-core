package com.bf.auth.service;

import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;

import java.util.UUID;

public interface StaffService {

    StaffResponse createStaff(UUID tenantId, CreateStaffRequest request);

    StaffLoginResponse loginStaff(UUID tenantId, StaffLoginRequest request);
}
