package com.bf.kitchen.internal.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class KitchenReceiveItemDto {

    @NotNull(message = "orderItemId is required")
    private UUID orderItemId;

    private UUID productId;
    private UUID categoryId;
    private UUID variantId;

    @NotBlank(message = "productName is required")
    private String productName;

    private String variantName;

    @Min(value = 1, message = "Quantity must be at least 1")
    @Builder.Default
    private int quantity = 1;

    private String note;
    private String optionsSummary;
    private JsonNode options;
    private JsonNode quote;
}
