package com.bf.auth.dto.response;

import java.util.List;
import java.util.UUID;

/** Public choices only; the approval POST still validates credentials and current authority. */
public record ReceiptApproverPage(
        List<ReceiptApprover> content, int page, int size, long totalElements, int totalPages) {
    public record ReceiptApprover(UUID approverId, String displayName, String roleCode) {}
}
