package com.bf.auth.service;

import org.springframework.http.server.PathContainer;
import org.springframework.web.util.pattern.PathPattern;
import org.springframework.web.util.pattern.PathPatternParser;

import java.util.Arrays;
import java.util.List;
import java.util.Set;

/** Optional tenant restrictions only. The receiving service still enforces its fixed role policy. */
public enum RolePermission {
    CANCEL_ITEM(Set.of("CASHIER", "MANAGER"), "/orders/*/items/*/cancel"),
    DISCOUNT(Set.of("CASHIER", "MANAGER"), "/orders/*/discounts", "/orders/*/demo-discounts",
            "/orders/*/discount-approval", "/orders/*/discount-approvers"),
    REFUND(Set.of("MANAGER"), "/orders/*/refund"),
    SHIFT_REPORT(Set.of("MANAGER"), "/cashbook/branch-shifts"),
    STOCK_EXPORT(Set.of("MANAGER", "STOREKEEPER"), "/stock-balances/export", "/stock-movements/export"),
    STOCK_COST(Set.of("MANAGER", "STOREKEEPER"), "/ingredients/**", "/stock-balances/**",
            "/stock-movements/**", "/stock-receipts/**", "/inventory/stocktakes/**",
            "/production-batches/**", "/production-lots/**", "/processing-documents/**",
            "/production-costs/**", "/production-deficits/**"),
    EDIT_MENU(Set.of("MANAGER", "KITCHEN"), "/products/**", "/categories/**");

    private final Set<String> roles;
    private final List<PathPattern> patterns;

    RolePermission(Set<String> roles, String... paths) {
        this.roles = roles;
        this.patterns = Arrays.stream(paths)
                .map(path -> PathPatternParser.defaultInstance.parse("/api/v1" + path))
                .toList();
    }

    public boolean supports(String role) {
        return role != null && roles.contains(role);
    }

    boolean applies(String role, String method, PathContainer route) {
        if (!supports(role)) {
            return false;
        }
        boolean read = "GET".equals(method) || "HEAD".equals(method);
        if ((this == EDIT_MENU && read) || (this == SHIFT_REPORT && !read)) {
            return false;
        }
        return patterns.stream().anyMatch(pattern -> pattern.matches(route));
    }
}
