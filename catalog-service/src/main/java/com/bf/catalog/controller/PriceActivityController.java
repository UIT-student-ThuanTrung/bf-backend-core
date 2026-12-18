package com.bf.catalog.controller;

import com.bf.catalog.service.PriceActivity;

import com.bf.common.dto.ApiResponse;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class PriceActivityController {
    private final PriceActivity activity;

    public PriceActivityController(PriceActivity activity) {
        this.activity = activity;
    }

    @PreAuthorize("hasRole('OWNER')")
    @GetMapping("/api/v1/products/owner-activity")
    public ResponseEntity<ApiResponse<PriceActivity.PriceActivityPage>> ownerPriceActivity(
            @RequestParam(required = false) UUID actor,
            @RequestParam(required = false) PriceActivity.Action action,
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(activity.read(actor, action, from, to, page)));
    }
}
