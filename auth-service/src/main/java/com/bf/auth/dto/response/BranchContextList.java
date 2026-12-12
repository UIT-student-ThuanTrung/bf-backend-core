package com.bf.auth.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;

import java.util.List;
import java.util.UUID;

public record BranchContextList(
        UUID tenantId,
        @Schema(
                        types = {"string", "null"},
                        format = "uuid")
                UUID currentBranchId,
        List<BranchContextSummary> branches,
        boolean canSwitch) {}
