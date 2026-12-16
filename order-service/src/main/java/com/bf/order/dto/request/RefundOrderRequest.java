package com.bf.order.dto.request;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.annotation.JsonProperty;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public record RefundOrderRequest(
        @NotBlank @Size(max = 500) String reason,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(maxLength = 128, description = "Completed external refund transfer reference, required for a single VietQR payment")
        String manualQrRefundReference,
        @JsonInclude(JsonInclude.Include.NON_NULL)
        @Schema(description = "Whole lines at paid gross for cash or one VietQR payment. Omit to refund the remaining balance.")
        List<UUID> orderItemIds,
        @JsonProperty(access = JsonProperty.Access.WRITE_ONLY)
        @Schema(description = "Owner PIN entered on the requesting manager POS after the refund window", pattern = "[0-9]{4}")
        String ownerPin) {
    @Override
    public String toString() {
        return "Refund request";
    }
}
