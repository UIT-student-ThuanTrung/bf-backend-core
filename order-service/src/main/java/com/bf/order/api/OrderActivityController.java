package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import com.bf.order.service.OrderActivity;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
public class OrderActivityController {
    private final OrderActivity report;

    public OrderActivityController(OrderActivity report) {
        this.report = report;
    }

    @GetMapping("/api/v1/orders/owner-activity")
    public ApiResponse<OrderActivity.PosActivityPage> listPosActivity(
            @RequestParam(required = false) UUID actor,
            @RequestParam(required = false) OrderActivity.Action action,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page) {
        return ApiResponse.success(report.list(actor, action, from, to, page));
    }
}
