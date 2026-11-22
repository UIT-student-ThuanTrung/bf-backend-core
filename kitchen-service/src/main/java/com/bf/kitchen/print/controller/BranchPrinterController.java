package com.bf.kitchen.print.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.print.dto.request.CreateBranchPrinterRequest;
import com.bf.kitchen.print.dto.request.UpdateBranchPrinterRequest;
import com.bf.kitchen.print.dto.response.BranchPrinterResponse;
import com.bf.kitchen.print.dto.response.PrintJobResponse;
import com.bf.kitchen.print.service.BranchPrinterService;
import com.bf.kitchen.print.service.PrintJobService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/print/printers")
@RequiredArgsConstructor
@Tag(name = "Branch Printer Configuration (US-31)", description = "Cấu hình máy in nhiệt LAN/USB/Bluetooth (58mm/80mm, tem ly) và máy in dự phòng cho chi nhánh")
public class BranchPrinterController {

    private final BranchPrinterService branchPrinterService;
    private final PrintJobService printJobService;

    @Operation(summary = "Lấy danh sách máy in của chi nhánh")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<List<BranchPrinterResponse>>> getPrinters(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        return ResponseEntity.ok(ApiResponse.success(branchPrinterService.getPrinters(effectiveBranchId), "Lấy danh sách máy in thành công"));
    }

    @Operation(summary = "Xem chi tiết cấu hình máy in")
    @GetMapping(value = "/{printerId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<BranchPrinterResponse>> getPrinterById(
            @PathVariable UUID printerId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        return ResponseEntity.ok(ApiResponse.success(branchPrinterService.getPrinterById(effectiveBranchId, printerId), "Lấy thông tin máy in thành công"));
    }

    @Operation(summary = "Thêm cấu hình máy in mới (LAN/USB/Bluetooth, 58/80mm/Tem ly, máy dự phòng)")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    public ResponseEntity<ApiResponse<BranchPrinterResponse>> createPrinter(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @Valid @RequestBody CreateBranchPrinterRequest request) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        BranchPrinterResponse created = branchPrinterService.createPrinter(effectiveBranchId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(created, "Tạo cấu hình máy in thành công"));
    }

    @Operation(summary = "Cập nhật cấu hình máy in")
    @PutMapping(value = "/{printerId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    public ResponseEntity<ApiResponse<BranchPrinterResponse>> updatePrinter(
            @PathVariable UUID printerId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @Valid @RequestBody UpdateBranchPrinterRequest request) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        return ResponseEntity.ok(ApiResponse.success(branchPrinterService.updatePrinter(effectiveBranchId, printerId, request), "Cập nhật cấu hình máy in thành công"));
    }

    @Operation(summary = "Vô hiệu hóa / xóa máy in")
    @DeleteMapping(value = "/{printerId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    public ResponseEntity<ApiResponse<Void>> deletePrinter(
            @PathVariable UUID printerId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        branchPrinterService.deletePrinter(effectiveBranchId, printerId);
        return ResponseEntity.ok(ApiResponse.success(null, "Đã vô hiệu hóa máy in"));
    }

    @Operation(summary = "Gửi lệnh in thử kiểm tra kết nối máy in (TEST_PAGE)")
    @PostMapping(value = "/{printerId}/test", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> testPrinter(
            @PathVariable UUID printerId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        PrintJobResponse job = printJobService.createTestPrintJob(effectiveBranchId, printerId, actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(job, "Đã tạo lệnh in thử kiểm tra máy in"));
    }

    private String resolveActorName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "Staff";
    }
}
