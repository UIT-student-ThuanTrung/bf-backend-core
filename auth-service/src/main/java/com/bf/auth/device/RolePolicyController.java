package com.bf.auth.device;

import com.bf.auth.device.RolePolicy.RoleMatrix;
import com.bf.auth.device.RolePolicy.RoleSetting;
import com.bf.common.dto.ApiResponse;

import jakarta.validation.Valid;

import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class RolePolicyController {
    private final RolePolicy policy;

    public RolePolicyController(RolePolicy policy) {
        this.policy = policy;
    }

    @GetMapping(RolePolicy.PATH)
    public ResponseEntity<ApiResponse<RoleMatrix>> rolePermissions(@RequestHeader("Authorization") String token) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(policy.read(token)));
    }

    @PutMapping(RolePolicy.PATH)
    public ResponseEntity<ApiResponse<RoleMatrix>> changeRolePermission(
            @RequestHeader("Authorization") String token, @Valid @RequestBody RoleSetting change) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(policy.update(token, change)));
    }
}
