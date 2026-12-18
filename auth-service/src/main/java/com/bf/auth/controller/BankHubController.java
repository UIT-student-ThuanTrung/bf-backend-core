package com.bf.auth.controller;

import com.bf.auth.dto.request.BankHubAccountSelection;
import com.bf.auth.dto.response.BankHubAccountResponse;
import com.bf.auth.dto.response.BankHubLinkResponse;
import com.bf.auth.dto.response.PaymentSettingsResponse;
import com.bf.auth.service.BankHubService;
import com.bf.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequiredArgsConstructor
@PreAuthorize("hasRole('OWNER')")
@RequestMapping("/api/v1/auth/branches/{branchId}/bank-hub")
public class BankHubController {
    private final BankHubService service;

    @PostMapping("/link")
    public ResponseEntity<ApiResponse<BankHubLinkResponse>> start(@PathVariable UUID branchId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(service.start(branchId)));
    }

    @GetMapping("/accounts")
    public ResponseEntity<ApiResponse<List<BankHubAccountResponse>>> accounts(@PathVariable UUID branchId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.success(service.accounts(branchId)));
    }

    @PutMapping("/account")
    public ResponseEntity<ApiResponse<PaymentSettingsResponse>> select(@PathVariable UUID branchId,
            @Valid @RequestBody BankHubAccountSelection request) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .body(ApiResponse.success(service.select(branchId, request.accountId())));
    }
}
