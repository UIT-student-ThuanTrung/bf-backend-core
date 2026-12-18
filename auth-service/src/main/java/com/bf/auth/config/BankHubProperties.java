package com.bf.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

@ConfigurationProperties("auth.bank-hub")
public record BankHubProperties(String clientId, String clientSecret, String ipnKey, @DefaultValue("true") boolean sandbox,
                                long transactionAmount) {
    public boolean configured() {
        return clientId != null && !clientId.isBlank() && clientSecret != null && !clientSecret.isBlank()
                && ipnKey != null && ipnKey.length() >= 32 && transactionAmount > 0;
    }

    @Override
    public String toString() {
        return "SePay Bank Hub configuration";
    }
}
