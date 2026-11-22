package com.bf.kitchen.print.service;

import com.bf.kitchen.print.dto.request.CreateBranchPrinterRequest;
import com.bf.kitchen.print.dto.request.UpdateBranchPrinterRequest;
import com.bf.kitchen.print.dto.response.BranchPrinterResponse;
import com.bf.kitchen.print.entity.BranchPrinter;
import com.bf.kitchen.print.enums.PrinterRole;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface BranchPrinterService {

    List<BranchPrinterResponse> getPrinters(UUID branchId);

    BranchPrinterResponse getPrinterById(UUID branchId, UUID printerId);

    BranchPrinterResponse createPrinter(UUID branchId, CreateBranchPrinterRequest request);

    BranchPrinterResponse updatePrinter(UUID branchId, UUID printerId, UpdateBranchPrinterRequest request);

    void deletePrinter(UUID branchId, UUID printerId);

    Optional<BranchPrinter> resolveTargetPrinter(UUID branchId, UUID explicitPrinterId, PrinterRole role, UUID prepAreaId);
}
