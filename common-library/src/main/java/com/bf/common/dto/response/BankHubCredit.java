package com.bf.common.dto.response;

import com.bf.common.dto.request.VietQrTransfer;
import java.util.UUID;

public record BankHubCredit(UUID tenant, UUID branch, VietQrTransfer transfer) {
}
