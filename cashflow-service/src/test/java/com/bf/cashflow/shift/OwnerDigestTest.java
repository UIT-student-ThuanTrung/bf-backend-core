package com.bf.cashflow.shift;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

class OwnerDigestTest {
    @Test
    void restrictsScheduleToConfiguredDemoOwnerAndBranch() {
        var tenant = UUID.randomUUID();
        var branch = UUID.randomUUID();
        var owner = UUID.randomUUID();
        var auth = new TestingAuthenticationToken(owner.toString(), null, "ROLE_OWNER");
        var env = new MockEnvironment();
        env.setActiveProfiles("test");
        var scope = tenant + ":" + branch + ":" + owner;
        var service = new OwnerDigest(null, env, scope, 2525);
        var alertsOnly = new OwnerDigest.Schedule(false, true, "18:30");
        try {
            TenantContextHolder.setTenantId(tenant);
            TenantContextHolder.setBranchId(branch);
            assertEquals(alertsOnly, service.saveOwnerDigest(auth, alertsOnly).data());
            var manager = new TestingAuthenticationToken(owner.toString(), null, "ROLE_MANAGER");
            assertThrows(ResponseStatusException.class, () -> service.saveOwnerDigest(manager, alertsOnly));
            env.setActiveProfiles("demo", "production");
            var disabled = new OwnerDigest(null, env, scope, 2525);
            assertThrows(ResponseStatusException.class, () -> disabled.ownerDigestSchedule(auth));
            TenantContextHolder.setBranchId(UUID.randomUUID());
            assertThrows(ResponseStatusException.class, () -> service.ownerDigestSchedule(auth));
            TenantContextHolder.setBranchId(branch);
            TenantContextHolder.setTenantId(UUID.randomUUID());
            assertThrows(ResponseStatusException.class, () -> service.ownerDigestSchedule(auth));
        } finally {
            TenantContextHolder.clear();
        }
    }

    @Test
    void excludesUnconfirmedCountAndUsesVietnamDate() {
        var id = UUID.randomUUID();
        var at = Instant.parse("2026-12-15T17:05:00Z");
        var day = LocalDate.parse("2026-12-16");
        var statement = new Settlement.Statement(id, id, "QA", id, id, at, at,
                "500000", "200000", "0", "700000", "200000", "-500000", null,
                1L, 0L, 1L, 0L, "200000", "0", "0", "0", "0", "0");
        var shifts = List.of(new Settlement.BranchShift(id, id, "QA", id, at,
                "VARIANCE_REVIEW", statement, null, null, null));
        var summary = OwnerDigest.summarize(day, shifts);
        assertTrue(summary.open());
        assertTrue(summary.largeVariance());
        assertTrue(summary.text().contains("Đã thu 0 VND"));
        assertFalse(OwnerDigest.summarize(day.minusDays(1), shifts).largeVariance());
    }
}
