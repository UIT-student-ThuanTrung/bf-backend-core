package com.bf.auth.device;

import com.bf.common.dto.ApiResponse;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class OwnerActivityController {
    private final OwnerActivity activity;

    public OwnerActivityController(OwnerActivity activity) {
        this.activity = activity;
    }

    @GetMapping(OwnerActivity.PATH)
    public ResponseEntity<ApiResponse<OwnerActivity.OwnerActivityPage>> ownerAuthActivity(
            @RequestHeader("Authorization") String token, @RequestParam(required = false) UUID actor,
            @RequestParam(required = false) OwnerActivity.Action action,
            @RequestParam(required = false) Instant from, @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(activity.read(token, actor, action, from, to, page)));
    }
}
