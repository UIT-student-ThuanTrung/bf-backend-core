package com.bf.auth.device;

import com.bf.common.dto.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/pos-devices")
@PreAuthorize("hasAnyRole('OWNER','MANAGER','CASHIER')")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Verified POS device result",
            useReturnTypeSchema = true),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "400",
            description = "Invalid fields",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "401",
            description = "Invalid, revoked or expired credential/device",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "403",
            description = "Role or scope forbidden",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "404",
            description = "POS unavailable in this branch",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "Operation or session binding conflict",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
})
public class PosDeviceController {
    private final PosDeviceService service;

    public PosDeviceController(PosDeviceService service) {
        this.service = service;
    }

    @Operation(operationId = "posDeviceList")
    @GetMapping
    public ResponseEntity<ApiResponse<List<PosDeviceApi.Device>>> list(
            @RequestHeader("Authorization") String authorization) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.list(authorization)));
    }

    @Operation(operationId = "posDeviceRegister")
    @PostMapping
    @PreAuthorize("hasAnyRole('OWNER','MANAGER')")
    public ResponseEntity<ApiResponse<PosDeviceApi.Device>> register(
            @RequestHeader("Authorization") String authorization,
            @Valid @RequestBody PosDeviceApi.Registration request) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.register(authorization, request)));
    }

    @GetMapping("/current")
    @Operation(
            operationId = "posDeviceCurrent",
            summary =
                    "Read the server-bound ACTIVE logical POS for this existing credential/refresh"
                            + " family",
            description =
                    "device=null means unbound. No token issuance or expiry extension; rotating"
                        + " refresh preserves the same server family binding. Device IDs are not"
                        + " hardware attestation or a role/branch grant.")
    public ResponseEntity<ApiResponse<PosDeviceApi.Context>> current(
            @RequestHeader("Authorization") String authorization) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.current(authorization)));
    }

    @Operation(operationId = "posDeviceBind")
    @PostMapping("/{deviceId}/bind")
    public ResponseEntity<ApiResponse<PosDeviceApi.Device>> bind(
            @RequestHeader("Authorization") String authorization, @PathVariable UUID deviceId) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.bind(authorization, deviceId)));
    }

    @Operation(operationId = "posDeviceRevoke")
    @PostMapping("/{deviceId}/revoke")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER')")
    public ResponseEntity<ApiResponse<PosDeviceApi.Device>> revoke(
            @RequestHeader("Authorization") String authorization, @PathVariable UUID deviceId) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.revoke(authorization, deviceId)));
    }
}
