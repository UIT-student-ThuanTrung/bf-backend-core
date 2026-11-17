package com.bf.inventory.policy;

import com.bf.inventory.consumption.ConsumptionEffectPlanner.Rational;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.UUID;

public final class QuantityPolicyModels {
    private QuantityPolicyModels() {}
    public enum UsageRule { DIVISIBLE, WHOLE_STOCK_UNIT }
    @io.swagger.v3.oas.annotations.media.Schema(name="QuantityPolicyProposal")
    public record Proposal(@NotNull UUID ingredientId, @NotBlank @Size(max=10) String stockUnit,
            @NotNull @Valid Rational quantum, @NotBlank String roundingMode, @NotNull UsageRule usageRule,
            @NotNull Instant effectiveFrom, @NotBlank @Size(max=500) String reason) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="QuantityPolicyApproval")
    public record Approval(@NotBlank @Pattern(regexp="[0-9a-f]{64}") String contentHash,
                           @NotBlank @Size(max=500) String reason) {}
    @io.swagger.v3.oas.annotations.media.Schema(name="QuantityPolicyView")
    public record View(UUID proposalId, UUID tenantId, UUID branchId, UUID ingredientId, long policyRevision,
            String stockUnit, Rational quantum, String roundingMode, UsageRule usageRule, Instant effectiveFrom,
            UUID proposedBy, String reason, String contentHash, String status, long version,
            UUID approvedBy, Instant approvedAt, String approvalReason) {}
    public record Result(View policy, boolean replayed) {}
}
