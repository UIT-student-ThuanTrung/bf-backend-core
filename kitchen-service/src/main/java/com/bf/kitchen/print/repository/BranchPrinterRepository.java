package com.bf.kitchen.print.repository;

import com.bf.kitchen.print.entity.BranchPrinter;
import com.bf.kitchen.print.enums.PrinterRole;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Repository
@Transactional
public interface BranchPrinterRepository extends JpaRepository<BranchPrinter, UUID> {

    List<BranchPrinter> findByBranchIdAndActiveTrueOrderByCreatedAtAsc(UUID branchId);

    Optional<BranchPrinter> findByIdAndBranchId(UUID id, UUID branchId);

    Optional<BranchPrinter> findByIdAndBranchIdAndActiveTrue(UUID id, UUID branchId);

    Optional<BranchPrinter> findByIdAndTenantIdAndBranchIdAndActiveTrue(UUID id, UUID tenantId, UUID branchId);

    List<BranchPrinter> findByBranchIdAndRoleAndActiveTrueOrderByCreatedAtAsc(UUID branchId, PrinterRole role);

    List<BranchPrinter> findByBranchIdAndPrepAreaIdAndActiveTrueOrderByCreatedAtAsc(UUID branchId, UUID prepAreaId);

    boolean existsByBranchIdAndNameIgnoreCaseAndActiveTrue(UUID branchId, String name);

    boolean existsByBranchIdAndNameIgnoreCaseAndActiveTrueAndIdNot(UUID branchId, String name, UUID id);

    boolean existsByBranchIdAndFallbackPrinterIdAndActiveTrue(UUID branchId, UUID fallbackPrinterId);
}
