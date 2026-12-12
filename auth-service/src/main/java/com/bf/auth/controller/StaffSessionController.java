package com.bf.auth.controller;

import com.bf.auth.dto.request.StaffRefreshRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.service.StaffSessionService;
import com.bf.common.dto.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;

import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StaffSessionController {
    private final StaffSessionService sessions;

    public StaffSessionController(StaffSessionService sessions) {
        this.sessions = sessions;
    }

    @Operation(
            summary = "Rotate a session refresh token (Owner or Staff)",
            description =
                    "Single-use opaque credential, bound to the original identity, tenant,"
                        + " branch and security revisions. Access lasts at most 15 minutes; the"
                        + " session expires eight hours after login without sliding renewal.")
    @PostMapping({"/api/v1/auth/staffs/refresh", "/api/v1/auth/refresh"})
    public ResponseEntity<ApiResponse<StaffLoginResponse>> refresh(
            @Valid @RequestBody StaffRefreshRequest request) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(
                        ApiResponse.success(
                                sessions.refresh(request.refreshToken()),
                                "Session refreshed"));
    }
}
