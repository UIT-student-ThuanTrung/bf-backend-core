package com.bf.auth.controller;

import com.bf.auth.dto.request.AssignStaffBranchRequest;
import com.bf.auth.dto.request.CreateStaffRequest;
import com.bf.auth.dto.request.StaffControl;
import com.bf.auth.dto.request.StaffLoginRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.dto.response.StaffUnlockResponse;
import com.bf.auth.service.StaffService;
import com.bf.common.dto.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/staffs")
@RequiredArgsConstructor
@Tag(
        name = "US-02: Staff Management",
        description =
                "Quản lý và tạo tài khoản nhân viên nội bộ theo cửa hàng (Username / Mã PIN 4 số)")
public class StaffController {

    private final StaffService staffService;

    @Operation(
            summary = "Lấy danh sách tài khoản nhân viên trong gian hàng",
            description =
                    "Chủ gian hàng xem toàn bộ nhân viên trong gian hàng; Quản lý chi nhánh chỉ"
                            + " xem nhân viên thuộc chi nhánh của mình.")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'MANAGER')")
    @GetMapping
    public ResponseEntity<ApiResponse<List<StaffResponse>>> listStaffs() {
        List<StaffResponse> response = staffService.listStaffs();
        return ResponseEntity.ok(
                ApiResponse.success(response, "Staff list retrieved successfully"));
    }

    @Operation(
            summary = "Tạo tài khoản nhân viên nội bộ (Staff PIN)",
            description =
                    "Chủ gian hàng hoặc Quản lý chi nhánh tạo tài khoản cho nhân viên với username"
                            + " đơn giản và mã PIN 4 số.")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'MANAGER')")
    @PostMapping
    public ResponseEntity<ApiResponse<StaffResponse>> createStaff(
            @Valid @RequestBody CreateStaffRequest request) {
        StaffResponse response = staffService.createStaff(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Staff account created successfully"));
    }

    @Operation(
            summary = "Gán chi nhánh cho nhân viên (Assign Branch)",
            description =
                    "Chủ gian hàng hoặc Quản lý chi nhánh gán nhân viên vào một chi nhánh. Nếu Quản"
                            + " lý gọi, hệ thống sẽ tự động gán chi nhánh của Quản lý đó.")
    @PreAuthorize("hasAnyRole('OWNER', 'ADMIN', 'MANAGER')")
    @PutMapping("/{staffId}/branch")
    public ResponseEntity<ApiResponse<StaffResponse>> assignBranch(
            @PathVariable UUID staffId,
            @RequestBody(required = false) AssignStaffBranchRequest request) {
        StaffResponse response = staffService.assignBranch(staffId, request);
        return ResponseEntity.ok(
                ApiResponse.success(response, "Staff assigned to branch successfully"));
    }

    @Operation(
            summary = "Đăng nhập nhân viên ca làm việc (Staff Login)",
            description =
                    "Tenant-scoped staff PIN login. Five consecutive failures lock login for five"
                        + " minutes. MANAGER requires six digits; other staff PINs contain four to"
                        + " six digits. Invalid credentials and locked accounts return the same"
                        + " error.")
    @PostMapping("/login")
    public ResponseEntity<ApiResponse<StaffLoginResponse>> loginStaff(
            @Valid @RequestBody StaffLoginRequest request) {
        StaffLoginResponse response = staffService.loginStaff(request);
        ResponseEntity.BodyBuilder builder = ResponseEntity.ok();
        if (response.refreshToken() != null && !response.refreshToken().isBlank()) {
            builder.header(
                    HttpHeaders.SET_COOKIE,
                    RefreshCookieSupport.buildRefreshCookie(
                                    response.refreshToken(), response.refreshExpiresAt())
                            .toString());
        }
        return builder.body(ApiResponse.success(response, "Staff authenticated successfully"));
    }

    @Operation(
            summary = "Mở khóa đăng nhập PIN nhân viên",
            description =
                    "Clears only the temporary login lock; never activates a disabled account."
                            + " OWNER is tenant-scoped; MANAGER is restricted to their branch.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping("/{staffId}/unlock-login")
    public ResponseEntity<ApiResponse<StaffUnlockResponse>> unlockLogin(
            @PathVariable UUID staffId) {
        StaffUnlockResponse response = staffService.unlockLogin(staffId);
        String message =
                response.wasLocked()
                        ? "Staff login unlocked"
                        : "Staff login is not currently locked";
        return ResponseEntity.ok(ApiResponse.success(response, message));
    }

    @Operation(summary = "Lock, restore or require PIN rotation for a staff account")
    @PreAuthorize("hasRole('OWNER')")
    @PostMapping("/{staffId}/control")
    public ResponseEntity<ApiResponse<Void>> control(
            @PathVariable UUID staffId, @Valid @RequestBody StaffControl input) {
        staffService.control(staffId, input);
        return ResponseEntity.ok(ApiResponse.success(null, "Đã cập nhật tài khoản nhân viên."));
    }

    @PreAuthorize("hasAnyRole('CASHIER', 'WAITER', 'STOREKEEPER')")
    @GetMapping("/branch-names")
    public ResponseEntity<ApiResponse<List<StaffService.StaffDisplay>>> branchNames() {
        return ResponseEntity.ok(ApiResponse.success(staffService.branchNames()));
    }

    @PreAuthorize("hasAnyRole('CASHIER', 'WAITER', 'KITCHEN')")
    @GetMapping("/current-branch")
    public ResponseEntity<ApiResponse<StaffService.CurrentBranch>> currentBranch() {
        return ResponseEntity.ok(ApiResponse.success(staffService.currentBranch()));
    }
}
