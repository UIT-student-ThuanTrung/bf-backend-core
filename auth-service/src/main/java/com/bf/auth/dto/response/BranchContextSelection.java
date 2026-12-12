package com.bf.auth.dto.response;

public record BranchContextSelection(
        String accessToken, String tokenType, long expiresIn, BranchContextSummary currentBranch) {}
