package com.bf.kitchen.security;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.PrepAreaProductMapping;
import com.bf.kitchen.entity.StaffPrepAreaAssignment;
import com.bf.kitchen.entity.enums.PrepTargetType;
import com.bf.kitchen.repository.PrepAreaProductMappingRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class KitchenScopeGuardTest {
    private final UUID tenant = UUID.randomUUID(), branch = UUID.randomUUID(), user = UUID.randomUUID(), product = UUID.randomUUID();
    private final StaffPrepAreaAssignmentRepository assignments = mock(StaffPrepAreaAssignmentRepository.class);
    private final PrepAreaRepository areas = mock(PrepAreaRepository.class);
    private final PrepAreaProductMappingRepository mappings = mock(PrepAreaProductMappingRepository.class);
    private final KitchenScopeGuard guard = new KitchenScopeGuard(assignments, areas, mappings);
    private PrepArea a;
    private PrepArea b;

    @BeforeEach
    void setup() {
        TenantContextHolder.setTenantId(tenant); TenantContextHolder.setBranchId(branch);
        role("KITCHEN");
        a = area("A"); a.setDefault(true); b = area("B");
        when(areas.findByBranchIdAndIsActiveTrue(branch)).thenReturn(List.of(a, b));
        when(mappings.findScopedMappings(tenant, branch)).thenReturn(List.of(mapping(a, PrepTargetType.PRODUCT)));
        assigned(a);
    }

    @AfterEach
    void cleanup() { TenantContextHolder.clear(); SecurityContextHolder.clearContext(); }

    private void role(String role) { InternalAuthFilter.setAuthenticationContext(user.toString(), role); }
    private PrepArea area(String code) {
        return PrepArea.builder().id(UUID.randomUUID()).tenantId(tenant).branchId(branch).areaCode(code).areaName(code).build();
    }
    private PrepAreaProductMapping mapping(PrepArea area, PrepTargetType type) {
        return PrepAreaProductMapping.builder().tenantId(tenant).branchId(branch).prepArea(area).targetType(type).targetId(product).build();
    }
    private void assigned(PrepArea... stations) {
        when(assignments.findByTenantIdAndBranchIdAndUserId(tenant, branch, user)).thenReturn(
                Arrays.stream(stations).<StaffPrepAreaAssignment>map(p -> StaffPrepAreaAssignment.builder().tenantId(tenant)
                        .branchId(branch).userId(user).prepArea(p).build()).toList());
    }

    @Test
    void assignedSingleStationAllowsButUnassignedAndInactiveDeny() {
        guard.product(branch, product, true);
        assertThat(guard.stations(branch, null)).isEqualTo(Set.of(a.getId()));
        assertThatThrownBy(() -> guard.station(branch, b)).isInstanceOf(AccessDeniedException.class);
        assigned();
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
        a.setActive(false); assigned(a);
        assertThat(guard.stations(branch, null)).isEmpty();
    }

    @Test
    void sharedProductDeniesKitchenEvenWhenAssignedAllButAllowsScopedManagers() {
        when(mappings.findScopedMappings(tenant, branch)).thenReturn(List.of(mapping(a, PrepTargetType.PRODUCT), mapping(b, PrepTargetType.PRODUCT)));
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
        assigned(a, b);
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
        for (String role : new String[]{"OWNER", "MANAGER"}) {
            role(role); guard.product(branch, product, true);
            assertThatThrownBy(() -> guard.product(UUID.randomUUID(), product, true)).isInstanceOf(AccessDeniedException.class);
        }
    }

    @Test
    void productPrecedenceIsPreservedButUnknownCategoryCannotBeGuessed() {
        when(mappings.findScopedMappings(tenant, branch)).thenReturn(List.of(mapping(a, PrepTargetType.PRODUCT), mapping(b, PrepTargetType.CATEGORY)));
        guard.product(branch, product, true);
        when(mappings.findScopedMappings(tenant, branch)).thenReturn(List.of(mapping(a, PrepTargetType.CATEGORY)));
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
        role("OWNER");
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void defaultAndSingleActiveFallbackNeedProvableEligibility() {
        when(mappings.findScopedMappings(tenant, branch)).thenReturn(List.of());
        guard.product(branch, product, true);
        a.setDefault(false);
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
        when(areas.findByBranchIdAndIsActiveTrue(branch)).thenReturn(List.of(a));
        guard.product(branch, product, true);
        a.setActive(false);
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    void foreignMappingOrAssignmentNeverGrantsAccess() {
        PrepAreaProductMapping foreign = mapping(a, PrepTargetType.PRODUCT); foreign.setTenantId(UUID.randomUUID());
        when(mappings.findScopedMappings(tenant, branch)).thenReturn(List.of(foreign));
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
        a.setTenantId(UUID.randomUUID());
        assertThat(guard.stations(branch, null)).isEmpty();
    }

    @Test
    void missingBranchRoleOrPrincipalNeverBecomesAuthority() {
        TenantContextHolder.setBranchId(null);
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
        TenantContextHolder.setBranchId(branch); role("WAITER");
        assertThatThrownBy(() -> guard.product(branch, product, true)).isInstanceOf(AccessDeniedException.class);
        SecurityContextHolder.clearContext();
        assertThatThrownBy(() -> guard.stations(branch, null)).isInstanceOf(AccessDeniedException.class);
    }
}
