package com.bf.auth.repository;

import com.bf.auth.entity.TenantSupportAccessLog;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import jakarta.persistence.LockModeType;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
public interface TenantSupportAccessLogRepository extends JpaRepository<TenantSupportAccessLog, UUID> {

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from TenantSupportAccessLog s where s.id=:id")
    Optional<TenantSupportAccessLog> findLockedById(@Param("id") UUID id);

    List<TenantSupportAccessLog> findByTenantIdAndRevokedAtIsNullAndExpiresAtAfter(UUID tenantId, Instant now);

    Optional<TenantSupportAccessLog> findFirstByTenantIdAndRevokedAtIsNullAndExpiresAtAfterOrderByCreatedAtDesc(UUID tenantId, Instant now);

    Page<TenantSupportAccessLog> findByTenantIdOrderByCreatedAtDesc(UUID tenantId, Pageable pageable);

    Page<TenantSupportAccessLog> findByAdminIdOrderByCreatedAtDesc(UUID adminId, Pageable pageable);
}

