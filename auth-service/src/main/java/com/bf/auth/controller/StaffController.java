package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.response.ApiResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.service.StaffService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/staffs")
@RequiredArgsConstructor
public class StaffController {

    private final StaffService staffService;

    @PostMapping
    public ResponseEntity<ApiResponse<StaffResponse>> createStaff(
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Valid @RequestBody CreateStaffRequest request
    ) {
        StaffResponse response = staffService.createStaff(tenantId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Staff account created successfully"));
    }
}
