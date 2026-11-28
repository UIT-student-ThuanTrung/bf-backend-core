package com.bf.kitchen.security;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.PrepAreaProductMapping;
import com.bf.kitchen.entity.enums.PrepTargetType;
import com.bf.kitchen.repository.PrepAreaProductMappingRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;

/** User-facing Kitchen authorization. Internal receivers keep their credential-checked entry points. */
@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class KitchenScopeGuard {
    private final StaffPrepAreaAssignmentRepository assignments;
    private final PrepAreaRepository areas;
    private final PrepAreaProductMappingRepository mappings;

    public UUID actor(UUID branch, String... roles) {
        if (branch == null || TenantContextHolder.getTenantId() == null || TenantContextHolder.isSystemScope()) { throw denied(); }
        BranchSecurityResolver.resolveBranchId(branch);
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated() || auth instanceof AnonymousAuthenticationToken) { throw denied(); }
        Set<String> permitted = Set.of(roles);
        if (auth.getAuthorities().stream().noneMatch(a -> permitted.contains(a.getAuthority().replaceFirst("^ROLE_", "")))) {
            throw denied();
        }
        try { return UUID.fromString(auth.getName()); } catch (IllegalArgumentException failure) { throw denied(); }
    }

    private boolean kitchenOnly() {
        Set<String> roles = SecurityContextHolder.getContext().getAuthentication().getAuthorities().stream()
                .map(a -> a.getAuthority().replaceFirst("^ROLE_", "")).collect(Collectors.toSet());
        return roles.contains("KITCHEN") && !roles.contains("OWNER") && !roles.contains("MANAGER");
    }

    private boolean inScope(PrepArea area, UUID branch) {
        return area != null && area.isActive() && branch.equals(area.getBranchId())
                && TenantContextHolder.requireTenantId().equals(area.getTenantId());
    }

    public Set<UUID> stations(UUID branch, UUID requested) {
        UUID user = actor(branch, "OWNER", "MANAGER", "KITCHEN", "CASHIER", "WAITER");
        Set<UUID> result = new HashSet<>();
        if (kitchenOnly()) {
            assignments.findByTenantIdAndBranchIdAndUserId(TenantContextHolder.requireTenantId(), branch, user)
                    .stream().filter(a -> user.equals(a.getUserId()) && branch.equals(a.getBranchId())
                            && TenantContextHolder.requireTenantId().equals(a.getTenantId()) && inScope(a.getPrepArea(), branch))
                    .forEach(a -> result.add(a.getPrepArea().getId()));
        } else {
            areas.findByBranchIdAndIsActiveTrue(branch).stream().filter(a -> inScope(a, branch))
                    .forEach(a -> result.add(a.getId()));
        }
        if (requested != null) {
            if (!result.contains(requested)) { throw denied(); }
            return Set.of(requested);
        }
        return Set.copyOf(result);
    }

    public boolean restrictedToAssignedStations(UUID branch) {
        actor(branch, "OWNER", "MANAGER", "KITCHEN", "CASHIER", "WAITER");
        return kitchenOnly();
    }

    public void station(UUID branch, PrepArea area) {
        actor(branch, "OWNER", "MANAGER", "KITCHEN", "CASHIER", "WAITER");
        if (area == null || !branch.equals(area.getBranchId())
                || !TenantContextHolder.requireTenantId().equals(area.getTenantId())) { throw denied(); }
        // Active assignment constrains KITCHEN. Existing privileged historical reads remain branch-bound.
        if (kitchenOnly()) {
            if (!area.isActive()) { throw denied(); }
            stations(branch, area.getId());
        }
    }

    public void ticket(UUID branch, KitchenTicket ticket) {
        if (ticket == null || !branch.equals(ticket.getBranchId())
                || !TenantContextHolder.requireTenantId().equals(ticket.getTenantId())) { throw denied(); }
        station(branch, ticket.getPrepArea());
    }

    public void item(UUID branch, KitchenTicketItem item) {
        if (!branch.equals(item.getBranchId()) || !TenantContextHolder.requireTenantId().equals(item.getTenantId())) {
            throw denied();
        }
        ticket(branch, item.getTicket());
    }

    public void product(UUID branch, UUID product, boolean mutation) {
        if (mutation) { actor(branch, "OWNER", "MANAGER", "KITCHEN"); }
        else { actor(branch, "OWNER", "MANAGER", "KITCHEN", "CASHIER", "WAITER"); }
        if (!mutation && !kitchenOnly()) { return; }
        if (product == null) { throw denied(); }
        List<PrepAreaProductMapping> all = mappings.findScopedMappings(TenantContextHolder.requireTenantId(), branch);
        if (all.stream().anyMatch(m -> !branch.equals(m.getBranchId())
                || !TenantContextHolder.requireTenantId().equals(m.getTenantId()))) { throw denied(); }
        Set<UUID> eligible = all.stream().filter(m -> m.getTargetType() == PrepTargetType.PRODUCT
                        && product.equals(m.getTargetId()) && inScope(m.getPrepArea(), branch))
                .map(m -> m.getPrepArea().getId()).collect(Collectors.toSet());
        if (eligible.isEmpty()) {
            // Without a local product-category authority, CATEGORY eligibility cannot be guessed or fetched before authorization.
            if (all.stream().anyMatch(m -> m.getTargetType() == PrepTargetType.CATEGORY && inScope(m.getPrepArea(), branch))) {
                throw denied();
            }
            List<PrepArea> active = areas.findByBranchIdAndIsActiveTrue(branch).stream().filter(a -> inScope(a, branch)).toList();
            List<PrepArea> defaults = active.stream().filter(PrepArea::isDefault).toList();
            if (defaults.size() > 1) { throw denied(); }
            if (defaults.size() == 1) { eligible.add(defaults.getFirst().getId()); }
            else {
                // Existing routing picks an arbitrary active area here. Only a single candidate is provable.
                if (active.size() != 1) { throw denied(); }
                eligible.add(active.getFirst().getId());
            }
        }
        // Count the complete eligible set BEFORE intersecting actor assignments.
        if (kitchenOnly()) {
            if (mutation && eligible.size() != 1) { throw denied(); }
            if (!stations(branch, null).containsAll(eligible)) { throw denied(); }
        }
    }

    private static AccessDeniedException denied() {
        return new AccessDeniedException("Kitchen scope access denied");
    }
}
