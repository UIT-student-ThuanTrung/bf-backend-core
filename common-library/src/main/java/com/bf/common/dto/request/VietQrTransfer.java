package com.bf.common.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record VietQrTransfer(
        @JsonProperty("orderId") @Size(max = 32) String reference,
        @JsonProperty("bankaccount") @NotBlank @Size(max = 34) String account,
        @NotNull @Positive Long amount,
        @NotBlank @Size(max = 1) String transType,
        @JsonProperty("transactionid") @NotBlank @Size(max = 128) String transactionId,
        @JsonProperty("referencenumber") @NotBlank @Size(max = 128) String bankReference,
        @JsonProperty("transactiontime") @NotNull @Positive Long transactionTime
) {}
