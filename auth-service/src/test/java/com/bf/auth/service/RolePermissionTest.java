package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.http.server.PathContainer;

class RolePermissionTest {
    @Test
    void restrictsOnlyExistingActionsAndPreservesOwner() {
        for (var action : RolePermission.values()) {
            assertThat(action.supports("OWNER")).isFalse();
            assertThat(action.supports(null)).isFalse();
        }
        assertThat(RolePermission.REFUND.supports("CASHIER")).isFalse();
        assertThat(RolePermission.CANCEL_ITEM.applies("CASHIER", "POST",
                PathContainer.parsePath("/api/v1/orders/1/items/2/cancel"))).isTrue();
        assertThat(RolePermission.DISCOUNT.applies("CASHIER", "POST",
                PathContainer.parsePath("/api/v1/orders/1/demo-discounts"))).isTrue();
        assertThat(RolePermission.REFUND.applies("MANAGER", "POST",
                PathContainer.parsePath("/api/v1/orders/1/refund"))).isTrue();
        var shifts = PathContainer.parsePath("/api/v1/cashbook/branch-shifts");
        assertThat(RolePermission.SHIFT_REPORT.applies("MANAGER", "GET", shifts)).isTrue();
        var menu = PathContainer.parsePath("/api/v1/products/1");
        assertThat(RolePermission.EDIT_MENU.applies("MANAGER", "PUT", menu)).isTrue();
        assertThat(RolePermission.EDIT_MENU.applies("MANAGER", "GET", menu)).isFalse();
        var export = PathContainer.parsePath("/api/v1/stock-balances/export");
        assertThat(RolePermission.STOCK_EXPORT.applies("STOREKEEPER", "GET", export)).isTrue();
        assertThat(RolePermission.STOCK_COST.applies("STOREKEEPER", "GET", export)).isTrue();
        assertThat(RolePermission.STOCK_EXPORT.applies("STOREKEEPER", "GET",
                PathContainer.parsePath("/api/v1/stock-balances"))).isFalse();
    }
}
