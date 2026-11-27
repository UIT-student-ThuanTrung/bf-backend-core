package com.bf.auth.controller;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.AccessVerificationService;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

@SecurityScheme(name="accessVerifyMachine",type=SecuritySchemeType.HTTP,scheme="bearer",bearerFormat="Opaque ACCESS_VERIFY capability")
@RestController
public class InternalAccessVerificationController {
    public record Request(@Schema(accessMode=Schema.AccessMode.WRITE_ONLY,requiredMode=Schema.RequiredMode.REQUIRED) String credential,String method,String path,String profile) {
        @Override public String toString() { return "AccessVerificationRequest[REDACTED]"; }
    }
    private final AccessVerificationService service;
    public InternalAccessVerificationController(AccessVerificationService service) { this.service=service; }
    @Operation(security=@SecurityRequirement(name="accessVerifyMachine"),description="Purpose-only ACCESS_VERIFY. Exact credential/context binding; positive cache TTL zero.")
    @ApiResponses({@ApiResponse(responseCode="200",description="Request-bound verified decision"),
        @ApiResponse(responseCode="401",description="Invalid, revoked or expired credential"),
        @ApiResponse(responseCode="403",description="Purpose, scope or status forbidden"),
        @ApiResponse(responseCode="503",description="Authority unavailable or deadline exceeded")})
    @PostMapping("/internal/auth/v1/access-verify")
    public AccessVerificationService.Decision verify(@RequestBody Request request,Authentication authentication) {
        String expected=Map.of("api-gateway","GATEWAY","recipe-service","RECIPE","table-service","TABLE").get(authentication.getName());
        if(expected==null || !expected.equals(request.profile())) throw new RevocationOperationException(403);
        return service.verify(request.credential(),request.method(),request.path(),request.profile());
    }
}
