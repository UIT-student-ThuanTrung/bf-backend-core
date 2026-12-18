package com.bf.kitchen.print.repository;

import com.bf.kitchen.print.entity.PrintAuditLog;
import com.bf.kitchen.print.enums.PrintAuditAction;
import com.bf.kitchen.print.enums.PrintDocumentType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.UUID;

@Repository
@Transactional
public interface PrintAuditLogRepository extends JpaRepository<PrintAuditLog, UUID> {

    @Query("SELECT l FROM PrintAuditLog l WHERE l.branchId = :branchId " +
            "AND (:documentType IS NULL OR l.documentType = :documentType) " +
            "AND (:action IS NULL OR l.action = :action) " +
            "AND (:referenceId IS NULL OR l.referenceId = :referenceId) " +
            "ORDER BY l.createdAt DESC")
    List<PrintAuditLog> findLogsWithFilter(
            @Param("branchId") UUID branchId,
            @Param("documentType") PrintDocumentType documentType,
            @Param("action") PrintAuditAction action,
            @Param("referenceId") UUID referenceId);
}
