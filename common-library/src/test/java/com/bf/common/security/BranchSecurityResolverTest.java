package com.bf.common.security;

import com.bf.common.exception.BadRequestException;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@DisplayName("Unit Test: BranchSecurityResolver - Kiểm tra phân giải Branch và bảo mật đa chi nhánh")
class BranchSecurityResolverTest {

    private final UUID branchA = UUID.randomUUID();
    private final UUID branchB = UUID.randomUUID();

    @BeforeEach
    void verifiedTenant() {
        TenantContextHolder.setTenantId(UUID.randomUUID());
    }

    @Test
    void branchWithoutTenantIsNotAnExplicitServiceScope() {
        TenantContextHolder.clear();
        TenantContextHolder.setBranchId(branchA);
        assertThatThrownBy(() -> BranchSecurityResolver.resolveBranchId(branchA)).isInstanceOf(AccessDeniedException.class);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("UT-01: Cho phép nhân viên truy cập khi param trùng khớp với context branch")
    void shouldAllowAccess_WhenCashierRequestsSameBranch() {
        TenantContextHolder.setBranchId(branchA);
        setAuthentication("CASHIER");

        UUID resolved = BranchSecurityResolver.resolveBranchId(branchA);
        assertThat(resolved).isEqualTo(branchA);
    }

    @Test
    @DisplayName("UT-02: Cho phép nhân viên truy cập khi param null (tự động lấy từ context branch)")
    void shouldAllowAccess_WhenCashierRequestsNullParam() {
        TenantContextHolder.setBranchId(branchA);
        setAuthentication("CASHIER");

        UUID resolved = BranchSecurityResolver.resolveBranchId(null);
        assertThat(resolved).isEqualTo(branchA);
    }

    @Test
    @DisplayName("UT-03: Chặn nhân viên chi nhánh A cố tình truyền param chi nhánh B (Cross-branch violation)")
    void shouldRejectAccess_WhenCashierRequestsDifferentBranch() {
        TenantContextHolder.setBranchId(branchA);
        setAuthentication("CASHIER");

        assertThatThrownBy(() -> BranchSecurityResolver.resolveBranchId(branchB))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Access denied: You do not have permission to access data from another branch");
    }

    @Test
    @DisplayName("UT-04: OWNER role alone cannot authorize another branch")
    void shouldDenyRoleOnlyOwnerCrossBranch() {
        TenantContextHolder.setBranchId(branchA);
        setAuthentication("ROLE_OWNER");

        assertThatThrownBy(() -> BranchSecurityResolver.resolveBranchId(branchB)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("UT-05: ADMIN role alone cannot authorize another branch")
    void shouldDenyRoleOnlyAdminCrossBranch() {
        TenantContextHolder.setBranchId(branchA);
        setAuthentication("ROLE_ADMIN");

        assertThatThrownBy(() -> BranchSecurityResolver.resolveBranchId(branchB)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("UT-06: SUPER_ADMIN role alone cannot authorize another branch")
    void shouldDenyRoleOnlySuperAdminCrossBranch() {
        TenantContextHolder.setBranchId(branchA);
        setAuthentication("ROLE_SUPER_ADMIN");

        assertThatThrownBy(() -> BranchSecurityResolver.resolveBranchId(branchB)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("UT-07: Cho phép truy cập khi chạy trong System Scope")
    void shouldAllowAccess_WhenRunningInSystemScope() {
        TenantContextHolder.setBranchId(branchA);
        TenantContextHolder.setSystemScope(true);
        setAuthentication("STAFF");

        assertThat(BranchSecurityResolver.resolveBranchId(branchB)).isEqualTo(branchB);
    }

    @Test
    @DisplayName("UT-08: Missing context cannot be replaced by a request parameter")
    void shouldDenyParamBranch_WhenContextBranchIsNull() {
        assertThatThrownBy(() -> BranchSecurityResolver.resolveBranchId(branchA)).isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("UT-09: Ném BadRequestException khi cả param lẫn context đều null")
    void shouldThrowBadRequest_WhenBothParamAndContextAreNull() {
        assertThatThrownBy(() -> BranchSecurityResolver.resolveBranchId(null))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Missing branch information");
    }

    @Test
    @DisplayName("UT-10: Chặn nhân viên truy cập khi context branch là null (chưa gán chi nhánh)")
    void shouldRejectAccess_WhenStaffHasNullContextBranch() {
        setAuthentication("CASHIER");
        assertThatThrownBy(() -> BranchSecurityResolver.resolveBranchId(branchA))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Access denied: Staff user is not assigned to any branch");
    }

    private void setAuthentication(String role) {
        String authority = role.startsWith("ROLE_") ? role : "ROLE_" + role;
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                        UUID.randomUUID().toString(),
                        null,
                        List.of(new SimpleGrantedAuthority(authority))
                )
        );
    }
}
