package com.bf.ai.controller;

import com.bf.ai.dto.request.BillOcrReviewRequest;
import com.bf.ai.dto.response.BillOcrResponse;
import com.bf.ai.service.BillOcrService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1/ai/bill-ocr")
@RequiredArgsConstructor
public class BillOcrController {

    private final BillOcrService billOcrService;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @Operation(summary = "Extract and validate fields from a purchase bill image")
    public ResponseEntity<ApiResponse<BillOcrResponse>> extract(
            @AuthenticationPrincipal Jwt jwt,
            @RequestPart("file") MultipartFile file
    ) {
        BillOcrResponse response = billOcrService.extract(jwt, file);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @PostMapping(value = "/review", consumes = MediaType.APPLICATION_JSON_VALUE)
    @Operation(summary = "Record aggregate OCR review counts after saving a draft")
    public ResponseEntity<ApiResponse<Void>> recordReview(
            @AuthenticationPrincipal Jwt jwt,
            @Valid @RequestBody BillOcrReviewRequest request
    ) {
        billOcrService.recordReview(jwt, request);
        return ResponseEntity.ok(ApiResponse.success(null));
    }
}
