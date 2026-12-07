package com.bf.catalog.evidence;

import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.Parameters;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.parameters.RequestBody;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.io.IOException;
import java.util.Map;

@RestController
@RequestMapping(EvidenceSecurity.ROOT)
@RequiredArgsConstructor
public class EvidenceController {

    private final EvidenceService service;

    @Operation(operationId = "catalogEvidenceCapture", requestBody = @RequestBody(required = true,
            content = @Content(mediaType = "application/json",
                    schema = @Schema(implementation = EvidenceModels.CaptureRequest.class))))
    @Parameters({
        @Parameter(name = "X-Internal-Secret", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", accessMode = Schema.AccessMode.WRITE_ONLY)),
        @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", format = "uuid")),
        @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", format = "uuid"))
    })
    @PostMapping
    public ResponseEntity<ApiResponse<Map<String, Object>>> capture(
            @AuthenticationPrincipal EvidenceSecurity.Principal who, HttpServletRequest request
    ) throws IOException {
        return response(service.capture(who.scope(), EvidenceJson.parse(
                request.getInputStream().readNBytes(EvidenceJson.MAX_BYTES + 1))), null);
    }

    @Parameters({
        @Parameter(name = "X-Internal-Secret", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", accessMode = Schema.AccessMode.WRITE_ONLY)),
        @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", format = "uuid")),
        @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", format = "uuid"))
    })
    @Operation(operationId = "catalogEvidenceGet")
    @GetMapping("/{evidenceId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> get(
            @AuthenticationPrincipal EvidenceSecurity.Principal who,
            @PathVariable String evidenceId,
            @RequestHeader(value = "If-None-Match", required = false) String etag
    ) {
        return response(service.get(who.scope(), EvidenceJson.uuid(evidenceId)), etag);
    }

    @Operation(operationId = "catalogEvidenceClaim", requestBody = @RequestBody(required = true,
            content = @Content(mediaType = "application/json",
                    schema = @Schema(implementation = EvidenceModels.ClaimRequest.class))))
    @Parameters({
        @Parameter(name = "X-Internal-Secret", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", accessMode = Schema.AccessMode.WRITE_ONLY)),
        @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", format = "uuid")),
        @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", format = "uuid"))
    })
    @PostMapping("/{evidenceId}/binding-claims")
    public ResponseEntity<ApiResponse<Map<String, Object>>> claim(
            @AuthenticationPrincipal EvidenceSecurity.Principal who,
            @PathVariable String evidenceId,
            @RequestHeader(value = "If-Match", required = false) String etag,
            HttpServletRequest request
    ) throws IOException {
        return response(service.claim(who.scope(), EvidenceJson.uuid(evidenceId),
                EvidenceJson.parse(request.getInputStream().readNBytes(EvidenceJson.MAX_BYTES + 1)), etag), null);
    }

    @Parameters({
        @Parameter(name = "X-Internal-Secret", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", accessMode = Schema.AccessMode.WRITE_ONLY)),
        @Parameter(name = "X-Tenant-Id", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", format = "uuid")),
        @Parameter(name = "X-Branch-Id", in = ParameterIn.HEADER, required = true,
                schema = @Schema(type = "string", format = "uuid"))
    })
    @Operation(operationId = "catalogEvidenceClaimReceipt")
    @GetMapping("/{evidenceId}/binding-claims/{claimRequestId}")
    public ResponseEntity<ApiResponse<Map<String, Object>>> claimReceipt(
            @AuthenticationPrincipal EvidenceSecurity.Principal who,
            @PathVariable String evidenceId,
            @PathVariable String claimRequestId,
            @RequestHeader(value = "If-None-Match", required = false) String etag
    ) {
        return response(service.getClaim(who.scope(), EvidenceJson.uuid(evidenceId),
                EvidenceJson.uuid(claimRequestId)), etag);
    }

    private ResponseEntity<ApiResponse<Map<String, Object>>> response(EvidenceService.Receipt result, String etag) {
        if (result.etag().equals(etag)) {
            return ResponseEntity.status(HttpStatus.NOT_MODIFIED).eTag(result.etag()).build();
        }
        if (result.created()) {
            return ResponseEntity.status(HttpStatus.CREATED).eTag(result.etag())
                    .body(ApiResponse.created(result.data(), "Evidence committed"));
        }
        return ResponseEntity.ok().eTag(result.etag()).body(ApiResponse.success(result.data()));
    }
}
