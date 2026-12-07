package com.bf.ai.dto.response;

public record BillOcrIssueResponse(String code, String severity, String field, Integer lineIndex, String message) {
}
