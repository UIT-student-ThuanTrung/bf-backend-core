package com.bf.inventory.stocktake;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

public final class StocktakeModels {
    private StocktakeModels() {}
    public enum Scope { ALL, GROUP }
    public enum Reason { PREP_LOSS, SPOILAGE, COUNT_ERROR, UNKNOWN }
    public record Create(@NotNull Scope scope,@Size(max=60) String groupName) {}
    public record CountPart(@NotBlank @Size(max=120) String locationKey,
            @NotNull @DecimalMin("0") @Digits(integer=9,fraction=3) BigDecimal quantity,
            @NotBlank @Size(max=20) String unitName,@NotNull @PastOrPresent Instant observedAt,
            @NotNull @Digits(integer=9,fraction=3) BigDecimal netPhysicalChange,
            @NotBlank @Size(max=500) String reconciliationReference) {}
    public record Count(@NotNull @Size(max=1000) List<@NotNull @Valid CountPart> parts,Reason reasonCode) {}
    public record Action(@NotBlank @Size(max=500) String reason) {}
    public record ReviewInput(@NotNull Map<UUID,@NotNull @DecimalMin("0") @Digits(integer=12,fraction=2) BigDecimal> unitCostOverrides,
            @Size(max=500) String overrideReason) {
        public static ReviewInput defaults(){return new ReviewInput(Map.of(),null);}
    }
    public record Approve(@NotBlank String reviewFingerprint,
            @NotBlank @Size(max=500) String physicalReconciliationReference,@NotNull @Valid ReviewInput valuation) {}
    public record Detail(UUID detailId,UUID ingredientId,String name,String baseUnit,Map<String,BigDecimal> snapshotUnits,BigDecimal systemQty,
            BigDecimal snapshotCost,BigDecimal countedQty,BigDecimal diffQty,BigDecimal diffValue,Reason reasonCode,List<CountPart> parts) {}
    public record Stocktake(UUID stocktakeId,UUID tenantId,UUID branchId,Scope scope,String groupName,String status,long version,
            UUID roundId,Instant snapshotAt,long localRevision,UUID startedBy,UUID approvedBy,String thresholdMode,List<Detail> details) {}
    public record ReviewLine(UUID detailId,UUID ingredientId,BigDecimal systemQty,BigDecimal countedQty,BigDecimal diffQty,
            BigDecimal snapshotValueDifference,BigDecimal currentQty,BigDecimal changesSinceSnapshot,BigDecimal projectedQty,
            BigDecimal postingCost,String valuationStatus) {}
    public record Review(UUID stocktakeId,long version,UUID roundId,long currentRevision,String fingerprint,
            String thresholdMode,boolean managerParticipated,List<ReviewLine> lines) {}
}
