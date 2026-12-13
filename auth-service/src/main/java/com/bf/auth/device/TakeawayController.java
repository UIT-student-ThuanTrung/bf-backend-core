package com.bf.auth.device;

import com.bf.auth.device.TakeawayService.TakeawayChange;
import com.bf.auth.device.TakeawayService.TakeawayPolicy;
import com.bf.common.dto.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping(TakeawayService.PATH)
@PreAuthorize("hasRole('OWNER')")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Verified branch takeaway policy",
            useReturnTypeSchema = true),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "400",
            description = "Invalid fields",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "401",
            description = "Invalid, revoked or expired session",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "403",
            description = "Role or scope forbidden",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "404",
            description = "No branch configuration",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "Policy revision changed",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
})
public class TakeawayController {
    private final TakeawayService service;

    public TakeawayController(TakeawayService service) {
        this.service = service;
    }

    @GetMapping
    @Operation(operationId = "readTakeawayPolicy")
    public ResponseEntity<ApiResponse<TakeawayPolicy>> read(
            @RequestHeader("Authorization") String authorization) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.current(authorization)));
    }

    @PutMapping
    @Operation(operationId = "saveTakeawayPolicy")
    public ResponseEntity<ApiResponse<TakeawayPolicy>> save(
            @RequestHeader("Authorization") String authorization,
            @Valid @RequestBody TakeawayChange request) {
        return ResponseEntity.ok().header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.save(authorization, request)));
    }
}
