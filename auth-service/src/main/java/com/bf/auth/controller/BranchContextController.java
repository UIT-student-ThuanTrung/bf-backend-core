package com.bf.auth.controller;

import com.bf.auth.dto.request.CreateBranchRequest;
import com.bf.auth.dto.request.SwitchBranchRequest;
import com.bf.auth.dto.response.BranchContextList;
import com.bf.auth.dto.response.BranchContextSelection;
import com.bf.auth.dto.response.BranchContextSummary;
import com.bf.auth.service.BranchContextService;
import com.bf.common.dto.ApiResponse;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/auth")
@Tag(name = "Branch context", description = "Server-verified branch scope for US-40/US-45")
public class BranchContextController {
    private final BranchContextService service;

    @GetMapping("/branches")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','STOREKEEPER')")
    @Operation(
            summary = "List eligible active branches in the authenticated tenant",
            description =
                    "Tenant-profile only. OWNER sees active branches of the current owned tenant;"
                            + " MANAGER/STOREKEEPER sees only the assigned branch. No tenant/header"
                            + " override.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Verified branch context",
            useReturnTypeSchema = true)
    public ResponseEntity<ApiResponse<BranchContextList>> branches(
            @RequestHeader("Authorization") String authorization) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.list(authorization), "Verified branch context"));
    }

    @PostMapping("/branches")
    @PreAuthorize("hasRole('OWNER')")
    @Operation(
            summary = "Create a branch in the current owned tenant",
            description = "When enabled, supports the configured active-branch cap of the current plan."
                    + " Existing branches remain accessible after a plan downgrade.")
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "BRANCH_CODE_ALREADY_EXISTS or BRANCH_PLAN_LIMIT_REACHED",
            content = @Content(mediaType = "application/json", schema = @Schema(implementation = ApiResponse.class)))
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "201",
            description = "Branch created",
            useReturnTypeSchema = true)
    public ResponseEntity<ApiResponse<BranchContextSummary>> createBranch(
            @RequestHeader("Authorization") String authorization,
            @Valid @RequestBody CreateBranchRequest request) {
        return ResponseEntity.status(HttpStatus.CREATED)
                .header("Cache-Control", "no-store")
                .body(ApiResponse.success(service.create(authorization, request), "Branch created"));
    }

    @PostMapping("/switch-branch")
    @PreAuthorize("hasRole('OWNER')")
    @Operation(
            summary = "Select an active branch of the current owned tenant",
            description =
                    "OWNER only. Issues a branch-bound access token for 900 seconds; no refresh"
                            + " token, user assignment mutation or tenant switch. Foreign/inactive"
                            + " targets return generic 404.")
    @ApiResponses({
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "200",
                description = "Branch selected",
                useReturnTypeSchema = true),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "400",
                description = "Invalid branch request",
                content =
                        @Content(
                                mediaType = "application/json",
                                schema = @Schema(implementation = ApiResponse.class))),
        @io.swagger.v3.oas.annotations.responses.ApiResponse(
                responseCode = "404",
                description = "Branch not available",
                content =
                        @Content(
                                mediaType = "application/json",
                                schema = @Schema(implementation = ApiResponse.class)))
    })
    public ResponseEntity<ApiResponse<BranchContextSelection>> switchBranch(
            @RequestHeader("Authorization") String authorization,
            @Valid @RequestBody SwitchBranchRequest request) {
        return ResponseEntity.ok()
                .header("Cache-Control", "no-store")
                .body(
                        ApiResponse.success(
                                service.select(authorization, request.branchId()),
                                "Branch selected"));
    }
}
