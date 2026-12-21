package com.bf.order.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.order.dto.response.OrderHistoryPage;
import com.bf.order.service.impl.OrderHistoryService;

import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OrderHistoryController {
    private final OrderHistoryService service;

    public OrderHistoryController(OrderHistoryService service) {
        this.service = service;
    }

    @GetMapping("/api/v1/orders")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    public ResponseEntity<ApiResponse<OrderHistoryPage>> list(@RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok(ApiResponse.success(service.list(page)));
    }
}
