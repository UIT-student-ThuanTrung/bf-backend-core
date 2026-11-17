package com.bf.catalog.evidence;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.*;
import java.util.*;

/** OpenAPI request shapes. EvidenceJson performs strict bounded parsing before any coercion. */
public final class EvidenceModels {
    private EvidenceModels() {}
    @Schema(name="CatalogEvidenceCaptureRequest")
    public record CaptureRequest(@Min(1) @Max(1) int schemaVersion,@NotNull UUID requestId,
        @NotNull UUID bindingRequestId,@NotNull UUID orderId,@NotNull UUID sendPartId,@NotNull UUID variantId,
        @Min(1) int quantity,@NotNull @Size(max=4096) List<UUID> selectedOptionItemIds) {}
    @Schema(name="CatalogEvidenceClaimRequest")
    public record ClaimRequest(@Min(1) @Max(1) int schemaVersion,@NotNull UUID claimRequestId,
        @NotNull UUID bindingRequestId,@NotNull UUID orderId,@NotNull UUID sendPartId,
        @NotNull @Pattern(regexp="[0-9a-f]{64}") String evidenceDigest,
        @NotNull @Pattern(regexp="[0-9a-f]{64}") String bindingContentDigest) {}
}
