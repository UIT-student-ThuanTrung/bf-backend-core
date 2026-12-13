package com.bf.cashflow.cashbook;

import com.bf.cashflow.shift.ShiftPolicyService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;

import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

@SecurityScheme(
        name = "cashbookBearer",
        type = SecuritySchemeType.HTTP,
        scheme = "bearer",
        bearerFormat = "JWT")
@SecurityRequirement(name = "cashbookBearer")
@ApiResponses({
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Committed result in the verified branch"),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "400",
            description = "Invalid fields or filter",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "401",
            description = "Invalid or revoked session",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "403",
            description = "Verified management role and branch required",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "404",
            description = "Entry or image unavailable in this scope",
            content = @Content(schema = @Schema(implementation = ApiResponse.class))),
    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "409",
            description = "Operation identity conflict or selected shift is not OPEN",
            content = @Content(schema = @Schema(implementation = ApiResponse.class)))
})
@RestController
@RequestMapping("/api/v1/cashbook")
public class CashbookController {
    private final CashbookService service;

    private final ShiftPolicyService policies;

    @Operation(
            operationId = "currentShiftPolicy",
            summary =
                    "Read the policy for future shifts (empty list if not configured, otherwise one"
                            + " revision)")
    @GetMapping("/shift-policy")
    public ApiResponse<List<ShiftPolicyService.View>> policy(Authentication actor) {
        return ApiResponse.success(policies.current(scope(actor)));
    }

    @Operation(
            operationId = "configureShiftPolicy",
            summary =
                    "Append policy for future shifts. Use operationId as revision; retry identical"
                            + " content only.")
    @PostMapping("/shift-policy")
    public ApiResponse<ShiftPolicyService.View> configure(
            Authentication actor, @Valid @RequestBody ShiftPolicyService.Change change) {
        String role =
                actor.getAuthorities().stream()
                        .map(a -> a.getAuthority())
                        .filter(a -> "ROLE_OWNER".equals(a) || "ROLE_MANAGER".equals(a))
                        .map(a -> a.substring(5))
                        .findFirst()
                        .orElse(null);
        return ApiResponse.success(policies.configure(scope(actor), role, change));
    }

    public CashbookController(CashbookService service, ShiftPolicyService policies) {
        this.policies = policies;
        this.service = service;
    }

    @Operation(
            operationId = "cashbookList",
            summary = "Read cashbook and scoped fund balances",
            description =
                    "from is inclusive, until exclusive; timestamps are instants. Balances cover"
                        + " all committed entries in this branch, independent of fund/category"
                        + " filters; opening/closing are before the selected period boundaries."
                        + " With no from, opening is zero. Automatic entries remain append-only and"
                        + " uneditable. Category filter matches explicit manual category or"
                        + " existing automatic source code.")
    @GetMapping("/entries")
    public ApiResponse<CashbookApi.Page> list(
            Authentication actor,
            @RequestParam(required = false) String fund,
            @RequestParam(required = false) String category,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant until,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "50") int size) {
        return ApiResponse.success(
                service.page(
                        scope(actor),
                        new CashbookApi.Filter(fund, category, from, until, page, size)));
    }

    @Operation(operationId = "cashbookCategories")
    @GetMapping("/categories")
    public ApiResponse<List<String>> categories(Authentication actor) {
        return ApiResponse.success(service.categories(scope(actor)));
    }

    @Operation(
            operationId = "cashbookCreateManual",
            summary = "Create an immutable manual cashbook movement",
            description =
                    "OWNER/MANAGER only. Stable operationId binds actor, branch and business"
                        + " content including image. Exact retry returns committed entry; different"
                        + " content conflicts. Required category is supplied by the operator,"
                        + " existing categories are suggestions. CASH during an open shift requires"
                        + " explicit shiftId. No overdraft/approval threshold is invented. PNG/JPEG"
                        + " evidence is private; no public image URL.")
    @PostMapping("/manual")
    public ApiResponse<CashbookApi.Entry> create(
            Authentication actor, @Valid @RequestBody CashbookApi.Manual request) {
        return ApiResponse.success(service.create(scope(actor), request));
    }

    @Operation(operationId = "cashbookReversalStatus")
    @GetMapping("/entries/{entryId}/reversal")
    public ApiResponse<CashbookApi.ReversalStatus> reversalStatus(
            Authentication actor, @PathVariable long entryId) {
        return ApiResponse.success(service.reversalStatus(scope(actor), entryId));
    }

    @Operation(
            operationId = "cashbookReverseManual",
            summary = "Reverse one whole locked manual entry in the current period")
    @PostMapping("/entries/{entryId}/reversal")
    public ApiResponse<CashbookApi.Entry> reverse(
            Authentication actor,
            @PathVariable long entryId,
            @Valid @RequestBody CashbookApi.Reversal input) {
        return ApiResponse.success(service.reverse(scope(actor), entryId, input));
    }

    @Operation(operationId = "cashbookGetEntry")
    @GetMapping("/entries/{entryId}")
    public ApiResponse<CashbookApi.Entry> entry(Authentication actor, @PathVariable long entryId) {
        return ApiResponse.success(service.entry(scope(actor), entryId));
    }

    @Operation(operationId = "cashbookDownloadAttachment")
    @GetMapping("/entries/{entryId}/attachment")
    public ResponseEntity<byte[]> attachment(Authentication actor, @PathVariable long entryId) {
        var image = service.image(scope(actor), entryId);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(image.contentType()))
                .cacheControl(CacheControl.noStore())
                .header("X-Content-Type-Options", "nosniff")
                .header("Content-Disposition", "attachment; filename=receipt")
                .body(image.content());
    }

    private static CashbookApi.Scope scope(Authentication actor) {
        return new CashbookApi.Scope(
                TenantContextHolder.getTenantId(),
                TenantContextHolder.getBranchId(),
                UUID.fromString(actor.getName()));
    }
}
