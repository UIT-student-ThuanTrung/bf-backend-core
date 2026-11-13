package com.bf.table.dto.response;

import java.util.UUID;

public record TableQrResponse(
        UUID tableId,
        UUID tenantId,
        UUID branchId,
        String tableCode,
        String tableName,
        String qrUrl,
        String qrPayload
) {
}
