package com.bf.auth.dto.response;

import java.util.UUID;

public record BranchContextSummary(
        UUID branchId, String branchCode, String name, String timezone) {}
