package com.bf.cashflow;

import com.bf.common.dto.ApiResponse;

import jakarta.validation.Valid;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;

@RestController
public class ReceiptExpenseController {
    private final ReceiptExpenseService service;
    private final String secret;

    public ReceiptExpenseController(
            ReceiptExpenseService service, @Value("${cashflow.inventory-secret}") String secret) {
        if (secret.isBlank()) {
            throw new IllegalArgumentException("Inventory service credential required");
        }
        this.service = service;
        this.secret = secret;
    }

    @PostMapping("/internal/cashflow/receipt-drawer")
    public ApiResponse<Void> receiveDrawer(
            @RequestHeader(value = "X-Inventory-Secret", required = false) String supplied,
            @Valid @RequestBody ReceiptExpenseService.DrawerExpense event) {
        requireInventory(supplied);
        service.receiveDrawer(event);
        return ApiResponse.success(null);
    }

    private void requireInventory(String supplied) {
        if (supplied == null
                || !MessageDigest.isEqual(
                        secret.getBytes(StandardCharsets.UTF_8),
                        supplied.getBytes(StandardCharsets.UTF_8))) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        }
    }

    @PostMapping("/internal/receipt-expenses")
    public ApiResponse<Void> receive(
            @RequestHeader(value = "X-Inventory-Secret", required = false) String supplied,
            @Valid @RequestBody ReceiptExpenseService.Expense event) {
        requireInventory(supplied);
        service.receive(event);
        return ApiResponse.success(null);
    }
}
