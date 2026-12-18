package com.bf.auth.config;

import java.util.Map;
import java.util.UUID;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties("auth.sepay")
public record SepayProperties(Map<String, Connection> branches) {
    public SepayProperties {
        branches = branches == null ? Map.of() : Map.copyOf(branches);
    }

    public Connection connection(UUID tenant, UUID branch) {
        return branches.get(tenant + ":" + branch);
    }

    public record Connection(String bankBin, String bankName, String accountNumber, String virtualAccount,
                             UUID bankAccountId, boolean sandbox,
                             String webhookSecret, String apiToken) {
        public String receivingAccount() {
            return virtualAccount == null || virtualAccount.isBlank() ? accountNumber : virtualAccount;
        }

        @Override
        public String toString() {
            return "SePay connection configuration";
        }
    }
}
