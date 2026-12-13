package com.bf.inventory.api;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.PurchaseModels.Transition;
import com.bf.inventory.service.PurchaseService;

import jakarta.validation.Valid;

import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReceiptDrawerController {
    private final PurchaseService purchases;

    public ReceiptDrawerController(PurchaseService purchases) {
        this.purchases = purchases;
    }

    @PostMapping("/internal/inventory/receipt-drawers")
    public ApiResponse<Transition> change(
            Authentication auth, @Valid @RequestBody Transition change) {
        if (auth == null
                || !"receipt-drawers".equals(auth.getPrincipal())
                || auth.getAuthorities().stream()
                        .noneMatch(a -> "ROLE_CASHFLOW_DRAWERS".equals(a.getAuthority()))) {
            throw new InventoryException(403, "Cashflow required");
        }
        purchases.changeDrawer(change);
        return ApiResponse.success(change);
    }
}
