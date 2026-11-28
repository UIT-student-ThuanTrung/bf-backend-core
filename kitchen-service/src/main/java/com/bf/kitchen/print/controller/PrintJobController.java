package com.bf.kitchen.print.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.print.dto.request.PrintJobActionRequests.ClaimPrintJobRequest;
import com.bf.kitchen.print.dto.request.PrintJobActionRequests.FailPrintJobRequest;
import com.bf.kitchen.print.dto.request.PrintJobActionRequests.OpenCashDrawerRequest;
import com.bf.kitchen.print.dto.request.PrintJobActionRequests.ReroutePrintJobRequest;
import com.bf.kitchen.print.dto.response.PrintAuditLogResponse;
import com.bf.kitchen.print.dto.response.PrintJobResponse;
import com.bf.kitchen.print.enums.PrintAuditAction;
import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.enums.PrintJobStatus;
import com.bf.kitchen.print.service.PrintJobService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/print")
@RequiredArgsConstructor
@Tag(name = "Print Queue, Failover & Audit Logs (US-31)", description = "Hàng đợi lệnh in, chống in trùng Redis lock, xử lý lỗi máy in, chuyển máy in dự phòng, mở két tiền và nhật ký in lại")
public class PrintJobController {

    private final PrintJobService printJobService;

    @Operation(summary = "Tra cứu hàng đợi lệnh in của chi nhánh")
    @GetMapping(value = "/jobs", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<List<PrintJobResponse>>> listJobs(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @RequestParam(required = false) List<PrintJobStatus> statuses,
            @RequestParam(required = false) UUID printerId,
            @RequestParam(required = false) PrintDocumentType documentType,
            @RequestParam(required = false) UUID orderId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        List<PrintJobResponse> jobs = printJobService.listJobs(effectiveBranchId, statuses, printerId, documentType, orderId);
        return ResponseEntity.ok(ApiResponse.success(jobs, "Lấy danh sách hàng đợi lệnh in thành công"));
    }

    @Operation(summary = "Xem chi tiết lệnh in (kèm ESC/POS, TSPL, HTML)")
    @GetMapping(value = "/jobs/{jobId}", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> getJobById(
            @PathVariable UUID jobId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "branchId", required = false) UUID branchId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        return ResponseEntity.ok(ApiResponse.success(printJobService.getJobById(effectiveBranchId, jobId), "Lấy chi tiết lệnh in thành công"));
    }

    @Operation(summary = "Thiết bị POS / Print Bridge khóa nhận lệnh in (Redis Lock chống in trùng)")
    @PostMapping(value = "/jobs/{jobId}/claim", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> claimJob(
            @PathVariable UUID jobId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @Valid @RequestBody ClaimPrintJobRequest request) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(headerBranchId);
        PrintJobResponse claimed = printJobService.claimJob(effectiveBranchId, jobId, request.deviceId(), actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(claimed, "Đã khóa nhận lệnh in thành công"));
    }

    @Operation(summary = "Xác nhận máy in đã in thành công (PRINTED)")
    @PatchMapping(value = "/jobs/{jobId}/ack", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> acknowledgeJob(
            @PathVariable UUID jobId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(headerBranchId);
        PrintJobResponse acked = printJobService.acknowledgeJob(effectiveBranchId, jobId, actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(acked, "Xác nhận in thành công"));
    }

    @Operation(summary = "Báo lỗi máy in (giữ hàng đợi, cảnh báo POS, hỗ trợ auto-failover)")
    @PatchMapping(value = "/jobs/{jobId}/fail", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> failJob(
            @PathVariable UUID jobId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @Valid @RequestBody FailPrintJobRequest request) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(headerBranchId);
        PrintJobResponse failed = printJobService.failJob(
                effectiveBranchId, jobId, request.errorCode(), request.errorMessage(), actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(failed, "Đã ghi nhận lỗi máy in và giữ lệnh trong hàng đợi"));
    }

    @Operation(summary = "Thử in lại lệnh đang FAILED trên cùng máy in")
    @PostMapping(value = "/jobs/{jobId}/retry", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> retryJob(
            @PathVariable UUID jobId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(headerBranchId);
        PrintJobResponse retried = printJobService.retryJob(effectiveBranchId, jobId, actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(retried, "Đã đưa lệnh in lỗi quay lại hàng đợi"));
    }

    @Operation(summary = "Chuyển lệnh in lỗi sang máy in dự phòng (tự re-render khổ 58/80mm)")
    @PostMapping(value = "/jobs/{jobId}/reroute", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> rerouteJob(
            @PathVariable UUID jobId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @RequestBody(required = false) ReroutePrintJobRequest request) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(headerBranchId);
        UUID targetPrinterId = request != null ? request.targetPrinterId() : null;
        String reason = request != null ? request.reason() : null;
        PrintJobResponse rerouted = printJobService.rerouteJob(
                effectiveBranchId, jobId, targetPrinterId, reason, actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(rerouted, "Đã chuyển lệnh in sang máy in dự phòng thành công"));
    }

    @Operation(summary = "Mở két tiền thủ công có ghi Audit Log")
    @PostMapping(value = "/cash-drawer/open", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> openCashDrawer(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @Valid @RequestBody OpenCashDrawerRequest request) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(headerBranchId);
        PrintJobResponse job = printJobService.openCashDrawer(
                effectiveBranchId, request.printerId(), request.reason(), actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(job, "Đã gửi lệnh mở két tiền và ghi nhật ký"));
    }

    @Operation(summary = "Xem nhật ký kiểm toán in, BẢN IN LẠI, mở két tiền và failover")
    @GetMapping(value = "/audit-logs", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    public ResponseEntity<ApiResponse<List<PrintAuditLogResponse>>> listAuditLogs(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @RequestParam(required = false) PrintDocumentType documentType,
            @RequestParam(required = false) PrintAuditAction action,
            @RequestParam(required = false) UUID referenceId) {
        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        List<PrintAuditLogResponse> logs = printJobService.listAuditLogs(effectiveBranchId, documentType, action, referenceId);
        return ResponseEntity.ok(ApiResponse.success(logs, "Lấy nhật ký in thành công"));
    }

    private String resolveActorName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "Staff";
    }
}
