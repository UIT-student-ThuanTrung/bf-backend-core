package com.bf.inventory.audit;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.security.InventoryIdentity;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
public record InventoryActivityController(InventoryActivity activity) {
    @GetMapping("/api/v1/inventory/owner-activity")
    public ResponseEntity<ApiResponse<InventoryActivity.ActivityPage>> ownerInventoryActivity(
            @AuthenticationPrincipal InventoryIdentity who,
            @RequestParam(required = false) UUID actor,
            @RequestParam(required = false) InventoryActivity.ActivityKind action,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok()
                .cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(activity.list(who, actor, action, from, to, page)));
    }
}
