package com.bf.kitchen.print.repository;

import com.bf.kitchen.print.entity.PrintJob;
import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.enums.PrintJobStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface PrintJobRepository extends JpaRepository<PrintJob, UUID> {

    Optional<PrintJob> findByIdAndBranchId(UUID id, UUID branchId);

    long countByBranchIdAndDocumentTypeAndReferenceIdAndStatus(
            UUID branchId, PrintDocumentType documentType, UUID referenceId, PrintJobStatus status);

    long countByBranchIdAndDocumentTypeAndReferenceIdAndStatusIn(
            UUID branchId, PrintDocumentType documentType, UUID referenceId, List<PrintJobStatus> statuses);

    @Query("SELECT j FROM PrintJob j WHERE j.branchId = :branchId " +
            "AND (:statuses IS NULL OR j.status IN :statuses) " +
            "AND (:printerId IS NULL OR j.printerId = :printerId) " +
            "AND (:documentType IS NULL OR j.documentType = :documentType) " +
            "AND (:orderId IS NULL OR j.orderId = :orderId) " +
            "ORDER BY j.createdAt ASC")
    List<PrintJob> findJobsWithFilter(
            @Param("branchId") UUID branchId,
            @Param("statuses") List<PrintJobStatus> statuses,
            @Param("printerId") UUID printerId,
            @Param("documentType") PrintDocumentType documentType,
            @Param("orderId") UUID orderId);
}
