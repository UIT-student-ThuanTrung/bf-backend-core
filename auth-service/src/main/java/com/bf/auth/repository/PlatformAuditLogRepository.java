package com.bf.auth.repository;

import com.bf.auth.entity.PlatformAuditLog;
import com.bf.auth.entity.enums.AuditAction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public interface PlatformAuditLogRepository extends JpaRepository<PlatformAuditLog, UUID>, JpaSpecificationExecutor<PlatformAuditLog> {

    Page<PlatformAuditLog> findAllByOrderByCreatedAtDesc(Pageable pageable);

    Page<PlatformAuditLog> findByTargetTenantIdOrderByCreatedAtDesc(UUID targetTenantId, Pageable pageable);

    Page<PlatformAuditLog> findByActionOrderByCreatedAtDesc(AuditAction action, Pageable pageable);

    Page<PlatformAuditLog> findByAdminIdOrderByCreatedAtDesc(UUID adminId, Pageable pageable);
}
