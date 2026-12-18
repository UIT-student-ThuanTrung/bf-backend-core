package com.bf.auth.dto.request;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

@JsonIgnoreProperties(ignoreUnknown = true)
public record BankHubNotification(@JsonProperty("transfer_type") String direction,
                                  @JsonProperty("transaction_id") String transactionId) {
}
