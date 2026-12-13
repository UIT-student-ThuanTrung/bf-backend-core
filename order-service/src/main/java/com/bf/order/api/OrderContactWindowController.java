package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import com.bf.order.service.OrderContactWindow;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

@RestController
public record OrderContactWindowController(OrderContactWindow policy) {

    @GetMapping("/api/v1/orders/{orderId}/contact/window")
    public ResponseEntity<ApiResponse<OrderContactWindow.ContactWindow>> contactWindow(@PathVariable UUID orderId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(policy.window(orderId)));
    }
}
