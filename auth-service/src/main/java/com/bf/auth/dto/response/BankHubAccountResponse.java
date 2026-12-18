package com.bf.auth.dto.response;

import java.util.UUID;

public record BankHubAccountResponse(UUID id, String bankBin, String bankName, String accountNumber,
                                     String accountName, boolean selected) {
}
