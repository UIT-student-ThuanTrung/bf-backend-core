package com.bf.auth.device;

import com.bf.auth.exception.IdentityOperationException;
import com.bf.common.dto.ApiResponse;

import io.swagger.v3.oas.annotations.Hidden;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;

@Hidden
@RestController
public class OrderTakeawayController {
    public static final String PATH = "/internal/order/takeaway-policy";
    private final TakeawayService service;
    private final String secret;
    private final String gateway;

    public OrderTakeawayController(
            TakeawayService service,
            @Value("${ORDER_DEP_BRANCH_SECRET:}") String secret,
            @Value("${security.internal.secret-key:}") String gateway) {
        this.service = service;
        this.secret = secret;
        this.gateway = gateway;
    }

    @PostMapping(PATH)
    public ApiResponse<TakeawayService.TakeawayPolicy> policy(
            @RequestHeader(value = "X-Internal-Secret", required = false) String supplied,
            @RequestHeader("X-Tenant-Id") UUID tenant,
            @RequestHeader("X-Branch-Id") UUID branch) {
        if (secret.isBlank() || secret.equals(gateway) || supplied == null
                || !MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new IdentityOperationException(403, "TAKEAWAY_CALLER_DENIED");
        }
        return ApiResponse.success(service.forOrder(tenant, branch));
    }
}
