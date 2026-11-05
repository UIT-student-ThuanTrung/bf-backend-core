package com.bf.cashflow;

import com.bf.common.dto.ApiResponse;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.*;

@RestController
public class ReceiptExpenseController {
    private final ReceiptExpenseService service;private final String secret;
    public ReceiptExpenseController(ReceiptExpenseService service,@Value("${cashflow.inventory-secret}") String secret){if(secret.isBlank())throw new IllegalArgumentException("Inventory service credential required");this.service=service;this.secret=secret;}
    @PostMapping("/internal/receipt-expenses")
    public ApiResponse<Void> receive(@RequestHeader(value="X-Inventory-Secret",required=false) String supplied,@Valid @RequestBody ReceiptExpenseService.Expense event){
        if(supplied==null||!MessageDigest.isEqual(secret.getBytes(StandardCharsets.UTF_8),supplied.getBytes(StandardCharsets.UTF_8)))throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.UNAUTHORIZED);
        service.receive(event);return ApiResponse.success(null);
    }
}
