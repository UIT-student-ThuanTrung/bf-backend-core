package com.bf.inventory.api;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import com.fasterxml.jackson.annotation.JsonSetter;
import com.fasterxml.jackson.annotation.Nulls;

public final class InventoryModels {
    private InventoryModels() {}
    public record Unit(@NotBlank @Size(max=20) String unitName,
                       @NotNull @DecimalMin(value="0", inclusive=false) @Digits(integer=10, fraction=4) BigDecimal factorToBase) {}
    public record CreateIngredient(
            @NotBlank @Pattern(regexp="[A-Za-z0-9_-]{1,50}") String ingredientCode,
            @NotBlank @Size(max=120) String name,
            @NotBlank @Size(max=10) String baseUnit,
            @Size(max=60) String groupName,
            UUID defaultSupplierId,
            @NotNull @DecimalMin("0") @Digits(integer=9, fraction=3) BigDecimal minStock,
            @NotNull @Size(max=50) List<@NotNull @Valid Unit> units,
            boolean allowDuplicateName,
            @Pattern(regexp="RAW|SEMI_FINISHED") String kind, @Min(1) @Max(5256000) Integer shelfLifeMinutes) {
        public CreateIngredient(String code,String name,String unit,String group,UUID supplier,BigDecimal min,List<Unit> units,boolean duplicate) {
            this(code,name,unit,group,supplier,min,units,duplicate,"RAW",null);
        }
    }
    // Setter binding distinguishes omitted PATCH fields from explicitly supplied nulls.
    public static class PatchIngredient {
        @Size(min=1,max=120) private String name;
        @DecimalMin("0") @Digits(integer=9,fraction=3) private BigDecimal minStock;
        private Boolean isActive;
        private boolean allowDuplicateName;
        @Min(1) @Max(5256000) private Integer shelfLifeMinutes;
        @com.fasterxml.jackson.annotation.JsonCreator
        public PatchIngredient() {}
        public PatchIngredient(String name,BigDecimal minStock,Boolean isActive,boolean allowDuplicateName) {
            this.name=name;this.minStock=minStock;this.isActive=isActive;this.allowDuplicateName=allowDuplicateName;
        }
        public String getName() { return name; }
        @JsonSetter(nulls=Nulls.FAIL) public void setName(String name) { this.name=name; }
        public BigDecimal getMinStock() { return minStock; }
        @JsonSetter(nulls=Nulls.FAIL) public void setMinStock(BigDecimal minStock) { this.minStock=minStock; }
        public Boolean getIsActive() { return isActive; }
        @JsonSetter(nulls=Nulls.FAIL) public void setIsActive(Boolean isActive) { this.isActive=isActive; }
        public boolean isAllowDuplicateName() { return allowDuplicateName; }
        public void setAllowDuplicateName(boolean value) { this.allowDuplicateName=value; }
        public String name() { return name; }
        public BigDecimal minStock() { return minStock; }
        public Boolean isActive() { return isActive; }
        public boolean allowDuplicateName() { return allowDuplicateName; }
        public Integer getShelfLifeMinutes(){return shelfLifeMinutes;}
        @JsonSetter(nulls=Nulls.FAIL) public void setShelfLifeMinutes(Integer value){this.shelfLifeMinutes=value;}
        public Integer shelfLifeMinutes(){return shelfLifeMinutes;}
    }
    public record Ingredient(UUID ingredientId, UUID tenantId, String ingredientCode,
            String name, String kind, String baseUnit, String groupName, UUID defaultSupplierId,
            BigDecimal avgCost, BigDecimal minStock, boolean isActive, long version, List<Unit> units, Integer shelfLifeMinutes) {
        public Ingredient(UUID id,UUID tenant,String code,String name,String kind,String unit,String group,UUID supplier,
                BigDecimal avg,BigDecimal min,boolean active,long version,List<Unit> units) {
            this(id,tenant,code,name,kind,unit,group,supplier,avg,min,active,version,units,null);
        }
    }
    public record Page<T>(List<T> content, int page, int size, long totalElements, long totalPages) {}
    public record Opening(@NotNull UUID confirmKey,
            @NotNull @DecimalMin(value="0",inclusive=false) @Digits(integer=9,fraction=3) BigDecimal quantity,
            @NotNull @DecimalMin("0") @Digits(integer=12,fraction=2) BigDecimal unitCost) {}
    public record Receipt(UUID receiptId, UUID ingredientId, UUID tenantId, UUID branchId, UUID confirmKey,
            BigDecimal quantity, BigDecimal unitCost) {}
}
