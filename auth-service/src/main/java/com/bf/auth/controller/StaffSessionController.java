package com.bf.auth.controller;

import com.bf.auth.dto.request.StaffRefreshRequest;
import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.service.StaffSessionService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.UnauthorizedException;

import io.swagger.v3.oas.annotations.Operation;

import jakarta.servlet.http.HttpServletResponse;

import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class StaffSessionController {
    private static final String REFRESH_TOKEN_PATTERN = "[A-Za-z0-9_-]{43}";
    private final StaffSessionService sessions;

    public StaffSessionController(StaffSessionService sessions) {
        this.sessions = sessions;
    }

    @Operation(
            summary = "Rotate a session refresh token (Owner or Staff)",
            description =
                    "Single-use opaque credential supplied via HttpOnly cookie or request body,"
                        + " bound to the original identity, tenant, branch and security revisions."
                        + " Access lasts at most 15 minutes; the session expires eight hours after"
                        + " login without sliding renewal.")
    @PostMapping({"/api/v1/auth/staffs/refresh", "/api/v1/auth/refresh"})
    public ResponseEntity<ApiResponse<StaffLoginResponse>> refresh(
            @RequestBody(required = false) StaffRefreshRequest request,
            @CookieValue(name = RefreshCookieSupport.COOKIE_NAME, required = false)
                    String cookieToken,
            HttpServletResponse servletResponse) {
        boolean bodySupplied = request != null && request.refreshToken() != null;
        String rawToken = bodySupplied ? request.refreshToken() : cookieToken;
        if (rawToken == null || !rawToken.matches(REFRESH_TOKEN_PATTERN)) {
            if (bodySupplied) {
                throw new BadRequestException("Invalid refresh token format");
            }
            if (cookieToken != null) {
                servletResponse.addHeader(
                        HttpHeaders.SET_COOKIE, RefreshCookieSupport.buildClearCookie().toString());
            }
            throw new UnauthorizedException("Invalid or expired refresh token");
        }
        try {
            StaffLoginResponse refreshed = sessions.refresh(rawToken);
            ResponseEntity.BodyBuilder builder =
                    ResponseEntity.ok().cacheControl(CacheControl.noStore());
            if (refreshed.refreshToken() != null && !refreshed.refreshToken().isBlank()) {
                builder.header(
                        HttpHeaders.SET_COOKIE,
                        RefreshCookieSupport.buildRefreshCookie(
                                        refreshed.refreshToken(), refreshed.refreshExpiresAt())
                                .toString());
            }
            return builder.body(ApiResponse.success(refreshed, "Session refreshed"));
        } catch (UnauthorizedException ex) {
            servletResponse.addHeader(
                    HttpHeaders.SET_COOKIE, RefreshCookieSupport.buildClearCookie().toString());
            throw ex;
        }
    }
}
