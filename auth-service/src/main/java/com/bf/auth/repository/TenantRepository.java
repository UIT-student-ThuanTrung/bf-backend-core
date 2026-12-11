package com.bf.auth.repository;

import com.bf.auth.dto.projection.PlanCountProjection;
import com.bf.auth.dto.projection.StatusCountProjection;
import com.bf.auth.dto.response.TenantPlatformSummaryResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.enums.SubscriptionPlan;
import com.bf.auth.entity.enums.TenantStatus;

import jakarta.persistence.LockModeType;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TenantRepository
        extends JpaRepository<Tenant, UUID>, JpaSpecificationExecutor<Tenant> {

    boolean existsByTenantCode(String tenantCode);

    Optional<Tenant> findByTenantCode(String tenantCode);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT tenant FROM Tenant tenant WHERE tenant.id = :id")
    Optional<Tenant> findLockedById(@Param("id") UUID id);

    List<Tenant> findAllByOwnerId(UUID ownerId);

    long countByStatus(TenantStatus status);

    long countBySubscriptionPlan(SubscriptionPlan plan);

    @Query("SELECT t.status AS status, COUNT(t) AS count FROM Tenant t GROUP BY t.status")
    List<StatusCountProjection> countGroupedByStatus();

    @Query(
            "SELECT t.subscriptionPlan AS plan, COUNT(t) AS count FROM Tenant t GROUP BY"
                    + " t.subscriptionPlan")
    List<PlanCountProjection> countGroupedBySubscriptionPlan();

    // JPQL constructor expressions require the fully qualified DTO name.
    @SuppressWarnings("checkstyle:NoInlineFqcn")
    @Query(
            value =
                    """
                    SELECT new com.bf.auth.dto.response.TenantPlatformSummaryResponse(
                        t.id,
                        t.tenantCode,
                        t.tenantName,
                        t.status,
                        t.subscriptionPlan,
                        t.planExpiresAt,
                        t.suspensionReason,
                        t.suspendedAt,
                        t.createdAt,
                        u.id,
                        u.fullName,
                        u.phone,
                        u.email
                    )
                    FROM Tenant t
                    LEFT JOIN User u ON t.ownerId = u.id
                    WHERE (:keyword IS NULL OR :keyword = ''
                           OR LOWER(t.tenantCode) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR LOWER(t.tenantName) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR (u.phone IS NOT NULL AND u.phone LIKE CONCAT('%', :keyword, '%'))
                           OR (u.email IS NOT NULL AND LOWER(u.email) LIKE LOWER(CONCAT('%', :keyword, '%'))))
                      AND (:status IS NULL OR t.status = :status)
                      AND (:plan IS NULL OR t.subscriptionPlan = :plan)
                    ORDER BY t.createdAt DESC
                    """,
            countQuery =
                    """
                    SELECT COUNT(t)
                    FROM Tenant t
                    LEFT JOIN User u ON t.ownerId = u.id
                    WHERE (:keyword IS NULL OR :keyword = ''
                           OR LOWER(t.tenantCode) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR LOWER(t.tenantName) LIKE LOWER(CONCAT('%', :keyword, '%'))
                           OR (u.phone IS NOT NULL AND u.phone LIKE CONCAT('%', :keyword, '%'))
                           OR (u.email IS NOT NULL AND LOWER(u.email) LIKE LOWER(CONCAT('%', :keyword, '%'))))
                      AND (:status IS NULL OR t.status = :status)
                      AND (:plan IS NULL OR t.subscriptionPlan = :plan)
                    """)
    Page<TenantPlatformSummaryResponse> searchTenants(
            @Param("keyword") String keyword,
            @Param("status") TenantStatus status,
            @Param("plan") SubscriptionPlan plan,
            Pageable pageable);
}
