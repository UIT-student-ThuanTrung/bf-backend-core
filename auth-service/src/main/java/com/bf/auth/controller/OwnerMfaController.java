package com.bf.auth.controller;

import com.bf.auth.dto.request.OwnerLoginRequest;
import com.bf.auth.dto.request.OwnerMfaRequests.Confirm;
import com.bf.auth.dto.request.OwnerMfaRequests.Reauthenticate;
import com.bf.auth.dto.request.OwnerMfaRequests.Recovery;
import com.bf.auth.dto.request.OwnerMfaRequests.Reenrollment;
import com.bf.auth.dto.request.OwnerMfaRequests.Verify;
import com.bf.auth.dto.response.OwnerLoginResponse;
import com.bf.auth.dto.response.OwnerMfaResponses.LoginResult;
import com.bf.auth.service.OwnerAuthService;
import com.bf.auth.service.OwnerMfaService;
import com.bf.auth.dto.response.OwnerMfaResponses.BackupCodes;
import com.bf.auth.dto.response.OwnerMfaResponses.Enrollment;
import com.bf.auth.dto.response.OwnerMfaResponses.LoginChallenge;
import com.bf.auth.dto.response.OwnerMfaResponses.OwnerMfaSession;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/auth/owner-mfa")
@SecurityScheme(name = "ownerMfaSession", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT")
public class OwnerMfaController {
    private final OwnerAuthService auth;
    private final OwnerMfaService mfa;

    public OwnerMfaController(OwnerAuthService auth, OwnerMfaService mfa) {
        this.auth = auth;
        this.mfa = mfa;
    }

    @PostMapping("/login")
    public ResponseEntity<ApiResponse<LoginResult>> login(@Valid @RequestBody OwnerLoginRequest request) {
        LoginResult result = auth.authenticateWithMfa(request);
        return result instanceof OwnerLoginResponse session
                ? session(session, OwnerMfaSession.from(session))
                : privateResponse(result);
    }

    @PostMapping("/verify")
    public ResponseEntity<ApiResponse<OwnerMfaSession>> verify(@Valid @RequestBody Verify request) {
        OwnerLoginResponse result = auth.verifyMfa(request.challengeToken(), request.code());
        return session(result, OwnerMfaSession.from(result));
    }

    @PostMapping("/recovery")
    public ResponseEntity<ApiResponse<LoginChallenge>> recover(@Valid @RequestBody Recovery request) {
        return privateResponse(mfa.recover(request.challengeToken(), request.backupCode()));
    }

    @PreAuthorize("hasRole('OWNER')")
    @SecurityRequirement(name = "ownerMfaSession")
    @PostMapping("/enrollment")
    public ResponseEntity<ApiResponse<Enrollment>> enroll(
            Authentication auth, @Valid @RequestBody Reauthenticate request) {
        return privateResponse(mfa.enroll(UUID.fromString(auth.getName()), request.password()));
    }

    @PreAuthorize("hasRole('OWNER')")
    @SecurityRequirement(name = "ownerMfaSession")
    @PostMapping("/enrollment/confirm")
    public ResponseEntity<ApiResponse<BackupCodes>> confirm(
            Authentication auth, @Valid @RequestBody Confirm request) {
        return privateResponse(mfa.confirm(UUID.fromString(auth.getName()), request.enrollmentToken(),
                request.code(), false));
    }

    @PostMapping("/re-enrollment")
    public ResponseEntity<ApiResponse<Enrollment>> reenroll(@Valid @RequestBody Reenrollment request) {
        return privateResponse(mfa.reenroll(request.challengeToken()));
    }

    @PostMapping("/re-enrollment/confirm")
    public ResponseEntity<ApiResponse<BackupCodes>> confirmRecovery(@Valid @RequestBody Confirm request) {
        return privateResponse(mfa.confirm(null, request.enrollmentToken(), request.code(), true));
    }

    private <T> ResponseEntity<ApiResponse<T>> privateResponse(T result) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(result));
    }

    private <T> ResponseEntity<ApiResponse<T>> session(OwnerLoginResponse result, T payload) {
        var builder = ResponseEntity.ok().cacheControl(CacheControl.noStore());
        if (result.refreshToken() != null && !result.refreshToken().isBlank()) {
            builder.header(HttpHeaders.SET_COOKIE,
                    RefreshCookieSupport.buildRefreshCookie(result.refreshToken(), result.refreshExpiresAt()).toString());
        }
        return builder.body(ApiResponse.success(payload));
    }
}
