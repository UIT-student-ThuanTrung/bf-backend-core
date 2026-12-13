package com.bf.auth.controller;

import com.bf.auth.dto.response.ReceiptApproverPage;
import com.bf.auth.service.ReceiptApprovalService;
import com.bf.common.dto.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/auth/receipt-approvals")
@PreAuthorize("hasAnyRole('OWNER','MANAGER','STOREKEEPER')")
public class ReceiptApprovalController {
    private final ReceiptApprovalService service;

    public ReceiptApprovalController(ReceiptApprovalService service) {
        this.service = service;
    }

    @GetMapping("/approvers")
    @Operation(
            summary = "US-14/US-44 UC-29 List receipt approver choices",
            description =
                    "Verified tenant/branch only. Paged active OWNER/MANAGER identifiers, display"
                        + " names and roles; no credential, PIN or grant. Eligibility mirrors"
                        + " existing receipt approval authority, not staff branch reassignment.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Eligible receipt approver page",
            useReturnTypeSchema = true)
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "400",
            description = "Invalid pagination",
            content =
                    @Content(
                            mediaType = "application/json",
                            schema = @Schema(implementation = ApiResponse.class)))
    public ResponseEntity<ApiResponse<ReceiptApproverPage>> approvers(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.approvers(page, size)));
    }

    @PostMapping
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "200",
                description = "Scoped receipt approval issued",
                useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "429",
                description = "Receipt PIN temporarily locked",
                content =
                        @Content(
                                mediaType = "application/json",
                                schema = @Schema(implementation = ApiResponse.class)))
    })
    public ResponseEntity<ApiResponse<ReceiptApprovalService.Approval>> approve(
            Authentication auth, @Valid @RequestBody ReceiptApprovalService.Request input) {
        var result = service.approve(UUID.fromString(auth.getName()), input);
        return result.status() == 200
                ? ResponseEntity.ok(ApiResponse.success(result.approval()))
                : ResponseEntity.status(result.status())
                        .body(ApiResponse.error(result.status(), result.message()));
    }

    @GetMapping("/{id}")
    public ApiResponse<ReceiptApprovalService.Approval> get(
            Authentication auth, @PathVariable UUID id) {
        return ApiResponse.success(service.get(UUID.fromString(auth.getName()), id));
    }

    @PutMapping("/pin")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER')")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "200",
                description = "Receipt approval PIN configured",
                useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "429",
                description = "Receipt PIN temporarily locked",
                content =
                        @Content(
                                mediaType = "application/json",
                                schema = @Schema(implementation = ApiResponse.class)))
    })
    public ResponseEntity<ApiResponse<Void>> enroll(
            Authentication auth, @Valid @RequestBody ReceiptApprovalService.PinEnrollment input) {
        var result = service.enroll(UUID.fromString(auth.getName()), input);
        return result.status() == 200
                ? ResponseEntity.ok(ApiResponse.success(null, result.message()))
                : ResponseEntity.status(result.status())
                        .body(ApiResponse.error(result.status(), result.message()));
    }
}
