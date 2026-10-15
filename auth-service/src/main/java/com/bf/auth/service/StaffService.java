package com.bf.auth.service;

import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;

public interface StaffService {

    StaffResponse createStaff(CreateStaffRequest request);

    StaffLoginResponse loginStaff(StaffLoginRequest request);
}
