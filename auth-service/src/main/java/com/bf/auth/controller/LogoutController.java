package com.bf.auth.controller;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.TokenRevocationService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@Slf4j
@RestController
@RequestMapping("/api/v1/auth")
@RequiredArgsConstructor
@Tag(name = "Authentication", description = "Các API xác thực, đăng nhập và đăng xuất")
public class LogoutController {

    private final TokenRevocationService tokenRevocationService;

    @Operation(
            summary = "Đăng xuất tài khoản",
            description = "Thu hồi Bearer JWT token hiện tại và đưa vào danh sách đen (Blacklist)"
    )
    @ApiResponses({
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "200",
                    description = "Durable revoke committed or exact authoritative replay confirmed"
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "401",
                    description = "Missing, invalid, unsupported or expired credential"
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "403",
                    description = "Credential scope or account status forbidden"
            ),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(
                    responseCode = "503",
                    description = "Revocation authority unavailable or commit outcome unknown"
            )
    })
    @PostMapping("/logout")
    public ResponseEntity<ApiResponse<Void>> logout(HttpServletRequest request) {
        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);
        if (authHeader == null || !authHeader.regionMatches(true, 0, "Bearer ", 0, 7)) {
            throw new RevocationOperationException(401);
        }
        tokenRevocationService.revokeToken(authHeader.substring(7).trim());
        return ResponseEntity.ok()
                .header(HttpHeaders.SET_COOKIE, RefreshCookieSupport.buildClearCookie().toString())
                .body(ApiResponse.success(null, "Logged out successfully"));
    }
}
