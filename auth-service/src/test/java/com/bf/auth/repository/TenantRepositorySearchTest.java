package com.bf.auth.repository;

import com.bf.auth.dto.projection.PlanCountProjection;
import com.bf.auth.dto.projection.StatusCountProjection;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
@Transactional
@DisplayName("Repository Test: TenantRepository Search & Metrics Queries (Task 2)")
class TenantRepositorySearchTest {

    @Autowired
    private TenantRepository tenantRepository;

    @Autowired
    private UserRepository userRepository;

    private User owner1;
    private User owner2;
    private Tenant tenant1;
    private Tenant tenant2;
    private Tenant tenant3;

    @BeforeEach
    void setUp() {
        // Thực thi trong System Scope để tạo data không bị vướng tenantFilter
        TenantContextHolder.executeAsSystem(() -> {
            owner1 = userRepository.save(User.builder()
                    .username("owner1@trasuatac.com")
                    .email("owner1@trasuatac.com")
                    .phone("0901111222")
                    .fullName("Nguyen Van Chu 1")
                    .roleCode("OWNER")
                    .status(UserStatus.ACTIVE)
                    .build());

            owner2 = userRepository.save(User.builder()
                    .username("owner2@phogiastruyen.com")
                    .email("owner2@phogiastruyen.com")
                    .phone("0988777666")
                    .fullName("Tran Van Chu 2")
                    .roleCode("OWNER")
                    .status(UserStatus.ACTIVE)
                    .build());

            tenant1 = tenantRepository.save(Tenant.builder()
                    .tenantCode("trasuatac")
                    .tenantName("Tra Sua Tac Chi Nhanh 1")
                    .ownerId(owner1.getId())
                    .status(TenantStatus.ACTIVE)
                    .subscriptionPlan(SubscriptionPlan.STARTER)
                    .planExpiresAt(Instant.now().plus(30, ChronoUnit.DAYS))
                    .build());

            tenant2 = tenantRepository.save(Tenant.builder()
                    .tenantCode("phogiastruyen")
                    .tenantName("Pho Gia Truyen Bat Dan")
                    .ownerId(owner2.getId())
                    .status(TenantStatus.SUSPENDED)
                    .subscriptionPlan(SubscriptionPlan.GROWTH)
                    .suspensionReason("Vi phạm điều khoản bản quyền")
                    .suspendedAt(Instant.now())
                    .build());

            tenant3 = tenantRepository.save(Tenant.builder()
                    .tenantCode("trasuaongtho")
                    .tenantName("Tra Sua Ong Tho")
                    .ownerId(owner1.getId())
                    .status(TenantStatus.ACTIVE)
                    .subscriptionPlan(SubscriptionPlan.FREE_TRIAL)
                    .build());

            return null;
        });
    }

    @Test
    @DisplayName("Tìm kiếm tenant theo mã gian hàng (tenantCode)")
    void testSearchTenants_ByTenantCode() {
        Page<TenantPlatformSummaryResponse> result = tenantRepository.searchTenants(
                "trasua", null, null, PageRequest.of(0, 10));

        assertThat(result.getTotalElements()).isEqualTo(2);
        assertThat(result.getContent()).extracting("tenantCode")
                .containsExactlyInAnyOrder("trasuatac", "trasuaongtho");
    }

    @Test
    @DisplayName("Tìm kiếm tenant theo số điện thoại chủ quán (phone)")
    void testSearchTenants_ByOwnerPhone() {
        Page<TenantPlatformSummaryResponse> result = tenantRepository.searchTenants(
                "0988777666", null, null, PageRequest.of(0, 10));

        assertThat(result.getTotalElements()).isEqualTo(1);
        TenantPlatformSummaryResponse summary = result.getContent().get(0);
        assertThat(summary.tenantCode()).isEqualTo("phogiastruyen");
        assertThat(summary.ownerPhone()).isEqualTo("0988777666");
        assertThat(summary.ownerFullName()).isEqualTo("Tran Van Chu 2");
        assertThat(summary.status()).isEqualTo(TenantStatus.SUSPENDED);
    }

    @Test
    @DisplayName("Lọc tenant kết hợp keyword, status và subscriptionPlan")
    void testSearchTenants_CombinedFilters() {
        Page<TenantPlatformSummaryResponse> result = tenantRepository.searchTenants(
                "trasua", TenantStatus.ACTIVE, SubscriptionPlan.STARTER, PageRequest.of(0, 10));

        assertThat(result.getTotalElements()).isEqualTo(1);
        assertThat(result.getContent().get(0).tenantCode()).isEqualTo("trasuatac");
    }

    @Test
    @DisplayName("Đếm số lượng tenant theo trạng thái (countByStatus)")
    void testCountByStatus() {
        long activeCount = tenantRepository.countByStatus(TenantStatus.ACTIVE);
        long suspendedCount = tenantRepository.countByStatus(TenantStatus.SUSPENDED);
        long inactiveCount = tenantRepository.countByStatus(TenantStatus.INACTIVE);

        assertThat(activeCount).isGreaterThanOrEqualTo(2);
        assertThat(suspendedCount).isGreaterThanOrEqualTo(1);
        assertThat(inactiveCount).isEqualTo(0);
    }

    @Test
    @DisplayName("Thống kê nhóm tenant theo trạng thái (countGroupedByStatus)")
    void testCountGroupedByStatus() {
        List<StatusCountProjection> grouped = tenantRepository.countGroupedByStatus();
        assertThat(grouped).isNotEmpty();

        boolean hasActive = grouped.stream().anyMatch(g -> g.getStatus() == TenantStatus.ACTIVE && g.getCount() >= 2);
        boolean hasSuspended = grouped.stream().anyMatch(g -> g.getStatus() == TenantStatus.SUSPENDED && g.getCount() >= 1);
        assertThat(hasActive).isTrue();
        assertThat(hasSuspended).isTrue();
    }

    @Test
    @DisplayName("Thống kê nhóm tenant theo gói cước (countGroupedBySubscriptionPlan)")
    void testCountGroupedBySubscriptionPlan() {
        List<PlanCountProjection> grouped = tenantRepository.countGroupedBySubscriptionPlan();
        assertThat(grouped).isNotEmpty();

        boolean hasStarter = grouped.stream().anyMatch(g -> g.getPlan() == SubscriptionPlan.STARTER);
        boolean hasGrowth = grouped.stream().anyMatch(g -> g.getPlan() == SubscriptionPlan.GROWTH);
        assertThat(hasStarter).isTrue();
        assertThat(hasGrowth).isTrue();
    }
}

