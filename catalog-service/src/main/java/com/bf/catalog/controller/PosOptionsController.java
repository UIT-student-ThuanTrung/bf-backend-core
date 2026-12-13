package com.bf.catalog.controller;

import com.bf.catalog.dto.response.PosOptionsResponse;
import com.bf.catalog.service.PosOptionsService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
@RequiredArgsConstructor
public class PosOptionsController {
    private final PosOptionsService options;

    @Operation(summary = "Xem tùy chọn gọi món tại chi nhánh hiện tại")
    @PreAuthorize("hasAnyRole('CASHIER','WAITER')")
    @GetMapping("/api/v1/products/{productId}/pos-options")
    public ApiResponse<PosOptionsResponse> posOptions(@PathVariable("productId") UUID productId) {
        return ApiResponse.success(options.get(productId));
    }
}
