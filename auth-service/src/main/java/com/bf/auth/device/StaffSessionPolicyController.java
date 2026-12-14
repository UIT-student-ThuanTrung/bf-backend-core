package com.bf.auth.device;

import com.bf.auth.device.StaffSessionPolicy.ChangeSessionPolicy;
import com.bf.auth.device.StaffSessionPolicy.LockedStaff;
import com.bf.auth.device.StaffSessionPolicy.SessionPolicy;
import com.bf.common.dto.ApiResponse;

import jakarta.validation.Valid;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
public class StaffSessionPolicyController {
    private final StaffSessionPolicy policy;

    public StaffSessionPolicyController(StaffSessionPolicy policy) {
        this.policy = policy;
    }

    @GetMapping(StaffSessionPolicy.PATH)
    public ResponseEntity<ApiResponse<SessionPolicy>> readSessionPolicy(@RequestHeader("Authorization") String token) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(policy.read(token)));
    }

    @PutMapping(StaffSessionPolicy.PATH)
    public ResponseEntity<ApiResponse<SessionPolicy>> updateSessionPolicy(
            @RequestHeader("Authorization") String token, @Valid @RequestBody ChangeSessionPolicy request) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(policy.update(token, request)));
    }

    @GetMapping(StaffSessionPolicy.LOCKED)
    public ResponseEntity<ApiResponse<List<LockedStaff>>> lockedStaff(@RequestHeader("Authorization") String token) {
        return ResponseEntity.ok().header("Cache-Control", "no-store").body(ApiResponse.success(policy.locked(token)));
    }
}
