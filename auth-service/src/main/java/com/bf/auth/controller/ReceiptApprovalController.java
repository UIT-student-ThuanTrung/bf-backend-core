package com.bf.auth.controller;

import com.bf.auth.service.ReceiptApprovalService;
import com.bf.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/auth/receipt-approvals")
@PreAuthorize("hasAnyRole('OWNER','MANAGER','STOREKEEPER')")
public class ReceiptApprovalController {
    private final ReceiptApprovalService service;
    public ReceiptApprovalController(ReceiptApprovalService service){this.service=service;}
    @PostMapping public ResponseEntity<?> approve(Authentication auth,@Valid @RequestBody ReceiptApprovalService.Request input){
        var result=service.approve(UUID.fromString(auth.getName()),input);
        return result.status()==200?ResponseEntity.ok(ApiResponse.success(result.approval())):ResponseEntity.status(result.status()).body(ApiResponse.error(result.status(),result.message()));
    }
    @GetMapping("/{id}") public ApiResponse<ReceiptApprovalService.Approval> get(Authentication auth,@PathVariable UUID id){return ApiResponse.success(service.get(UUID.fromString(auth.getName()),id));}
    @PutMapping("/pin")
    @PreAuthorize("hasAnyRole('OWNER','MANAGER')")
    public ResponseEntity<?> enroll(Authentication auth,@Valid @RequestBody ReceiptApprovalService.PinEnrollment input){var result=service.enroll(UUID.fromString(auth.getName()),input);return result.status()==200?ResponseEntity.ok(ApiResponse.success(null,result.message())):ResponseEntity.status(result.status()).body(ApiResponse.error(result.status(),result.message()));}
}
