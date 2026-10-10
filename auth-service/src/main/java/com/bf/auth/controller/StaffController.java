package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.response.ApiResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.service.StaffService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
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
@Tag(name = "US-02: Staff Management", description = "Quản lý và tạo tài khoản nhân viên nội bộ theo cửa hàng (Username / Mã PIN 4 số)")
public class StaffController {

    private final StaffService staffService;

    @Operation(
            summary = "Tạo tài khoản nhân viên nội bộ (Staff PIN)",
            description = "Chủ gian hàng tạo tài khoản cho nhân viên (Thu ngân, Bếp, Kho) với username đơn giản và mã PIN 4 số được mã hóa BCrypt."
    )
    @PostMapping
    public ResponseEntity<ApiResponse<StaffResponse>> createStaff(
            @Parameter(description = "ID gian hàng (Tenant ID)", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Valid @RequestBody CreateStaffRequest request
    ) {
        StaffResponse response = staffService.createStaff(tenantId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Staff account created successfully"));
    }
}
