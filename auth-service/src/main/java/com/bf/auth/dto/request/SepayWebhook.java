package com.bf.auth.dto.request;

public record SepayWebhook(Long id, String gateway, String transactionDate, String accountNumber, String subAccount,
                           String content,
                           String transferType, Long transferAmount, String referenceCode) {
}
