package com.bf.kitchen.push;

import com.bf.common.dto.ApiResponse;

import jakarta.validation.Valid;

import lombok.RequiredArgsConstructor;

import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/kitchen/waiter-push")
@PreAuthorize("hasRole('WAITER')")
public class WaiterPushController {
    private final WaiterSubscriptionService subscriptions;

    @GetMapping
    public ApiResponse<WaiterSubscriptionService.PushConfiguration> configuration() {
        return ApiResponse.success(subscriptions.configuration());
    }

    @PutMapping
    public ApiResponse<Integer> subscribe(@Valid @RequestBody WaiterSubscriptionService.Subscription request) {
        return ApiResponse.success(subscriptions.subscribe(request));
    }
}
