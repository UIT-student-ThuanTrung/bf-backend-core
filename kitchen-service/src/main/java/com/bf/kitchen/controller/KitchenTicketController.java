package com.bf.kitchen.controller;

import com.bf.common.dto.ApiResponse;
import com.bf.common.security.BranchSecurityResolver;
import com.bf.kitchen.dto.request.KdsHeartbeatRequest;
import com.bf.kitchen.dto.request.UpdateItemStatusRequest;
import com.bf.kitchen.dto.response.KdsStationHealthResponse;
import com.bf.kitchen.dto.response.KdsStationSyncResponse;
import com.bf.kitchen.dto.response.KitchenMetricsSummary;
import com.bf.kitchen.dto.response.KitchenTicketItemResponse;
import com.bf.kitchen.dto.response.KitchenTicketResponse;
import com.bf.kitchen.dto.response.PrintTicketResponse;
import com.bf.kitchen.dto.response.UndoItemStatusResponse;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.print.dto.request.PrintJobActionRequests.PrintTicketJobRequest;
import com.bf.kitchen.print.dto.response.PrintJobResponse;
import com.bf.kitchen.print.service.PrintJobService;
import com.bf.kitchen.service.KitchenTicketService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/kitchen")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "KDS Ticket & Item Management", description = "Màn hình KDS Bếp/Bar: cập nhật trạng"
                    + " thái 1 chạm, hoàn tác, phục vụ, in phiếu và cảnh báo quá hạn (US-11, US-31, EP04)")
public class KitchenTicketController {

    private final KitchenTicketService kitchenTicketService;
    private final PrintJobService printJobService;

    @Operation(summary = "Lấy danh sách phiếu chế biến (KDS/POS)",
            description = "Tra cứu các phiếu chế biến theo khu vực (prepAreaId) và trạng thái (QUEUED, IN_PROGRESS, READY...)")
    @GetMapping("/tickets")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER', 'WAITER')")
    public ResponseEntity<ApiResponse<List<KitchenTicketResponse>>> getTickets(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @RequestParam(required = false) UUID prepAreaId,
            @RequestParam(required = false) List<KitchenTicketStatus> statuses) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        List<KitchenTicketResponse> tickets = kitchenTicketService.getTickets(effectiveBranchId, prepAreaId, statuses);
        return ResponseEntity.ok(ApiResponse.success(tickets, "Lấy danh sách phiếu chế biến thành công"));
    }

    @Operation(summary = "Đồng bộ toàn bộ phiếu chưa hoàn tất khi KDS kết nối lại (US-10 Reconnect Resync)",
            description = "Trả toàn bộ phiếu chưa hoàn tất (QUEUED, IN_PROGRESS, READY) và phiếu"
                    + " có cảnh báo hủy/sửa chưa xác nhận theo thứ tự FIFO kèm latestSequenceNo.")
    @GetMapping("/stations/{prepAreaId}/sync")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<KdsStationSyncResponse>> syncStationTickets(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @PathVariable UUID prepAreaId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        KdsStationSyncResponse sync = kitchenTicketService.syncStationTickets(effectiveBranchId, prepAreaId);
        return ResponseEntity.ok(ApiResponse.success(sync, "Đồng bộ phiếu KDS khu vực thành công"));
    }

    @Operation(summary = "Thu ngân xem toàn bộ phiếu của một đơn hàng trên mọi khu vực (US-10)",
            description = "Hiển thị tổng hợp các phiếu Bếp/Bar thuộc cùng một orderId cho màn hình Thu ngân/POS.")
    @GetMapping("/orders/{orderId}/tickets")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER')")
    public ResponseEntity<ApiResponse<List<KitchenTicketResponse>>> getTicketsByOrder(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @PathVariable UUID orderId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        List<KitchenTicketResponse> tickets = kitchenTicketService.getTicketsByOrderId(effectiveBranchId, orderId);
        return ResponseEntity.ok(ApiResponse.success(tickets, "Lấy toàn bộ phiếu chế biến của đơn hàng thành công"));
    }

    @Operation(summary = "Gửi heartbeat trạng thái màn hình KDS (US-10 Fallback Print)",
            description = "KDS gửi nhịp tim định kỳ vào Redis TTL để theo dõi online/offline;"
                    + " nếu mất kết nối hệ thống tự bật cờ in phiếu bếp dự phòng.")
    @PostMapping("/stations/{prepAreaId}/heartbeat")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<KdsStationHealthResponse>> recordStationHeartbeat(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @PathVariable UUID prepAreaId,
            @Valid @RequestBody KdsHeartbeatRequest request) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        KdsStationHealthResponse health = kitchenTicketService.recordStationHeartbeat(
                effectiveBranchId, prepAreaId, request.deviceId(), request.status());
        return ResponseEntity.ok(ApiResponse.success(health, "Cập nhật nhịp tim KDS thành công"));
    }

    @Operation(summary = "Kiểm tra trạng thái online/offline của màn hình KDS khu vực (US-10)",
            description = "Cho phép POS kiểm tra trạm KDS có đang hoạt động hay cần in phiếu giấy dự phòng.")
    @GetMapping("/stations/{prepAreaId}/health")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER')")
    public ResponseEntity<ApiResponse<KdsStationHealthResponse>> getStationHealth(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @PathVariable UUID prepAreaId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        KdsStationHealthResponse health = kitchenTicketService.getStationHealth(effectiveBranchId, prepAreaId);
        return ResponseEntity.ok(ApiResponse.success(health, "Lấy trạng thái trạm KDS thành công"));
    }

    @Operation(summary = "Xác nhận đã xem cảnh báo món bị hủy/sửa trên KDS (US-10, US-29)",
            description = "Tắt trạng thái nổi bật cho món bị hủy/sửa sau khi đầu bếp/barista đã xác nhận.")
    @PostMapping("/items/{ticketItemId}/acknowledge-alert")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<KitchenTicketItemResponse>> acknowledgeItemAlert(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @PathVariable UUID ticketItemId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        KitchenTicketItemResponse response = kitchenTicketService.acknowledgeItemAlert(effectiveBranchId, ticketItemId, actorId);
        return ResponseEntity.ok(ApiResponse.success(response, "Đã xác nhận cảnh báo món trên KDS"));
    }

    @Operation(summary = "Xem chi tiết một phiếu chế biến",
            description = "Tra cứu chi tiết phiếu và các dòng món tương ứng theo ticketId")
    @GetMapping("/tickets/{ticketId}")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER', 'WAITER')")
    public ResponseEntity<ApiResponse<KitchenTicketResponse>> getTicketById(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @PathVariable UUID ticketId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(effectiveBranchId, ticketId);
        return ResponseEntity.ok(ApiResponse.success(ticket, "Lấy chi tiết phiếu chế biến thành công"));
    }

    @Operation(summary = "Cập nhật trạng thái món chỉ bằng 1 chạm (Mới -> Đang làm -> Hoàn tất)",
            description = "1 chạm chuyển trạng thái: nếu không truyền targetStatus, hệ thống"
                    + " tự động đẩy QUEUED -> IN_PROGRESS -> DONE; hoặc truyền đích danh targetStatus.")
    @PatchMapping("/items/{ticketItemId}/status")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<KitchenTicketItemResponse>> updateItemStatus(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @PathVariable UUID ticketItemId,
            @RequestBody(required = false) UpdateItemStatusRequest request) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        String actorName = resolveActorName();
        KitchenItemStatus targetStatus = (request != null) ? request.getTargetStatus() : null;

        KitchenTicketItemResponse response = kitchenTicketService.transitionItemStatus(
                effectiveBranchId, ticketItemId, targetStatus, actorId, actorName);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật trạng thái món thành công"));
    }

    @PostMapping("/items/{ticketItemId}/manual-status")
    @PreAuthorize("hasAnyRole('CASHIER', 'WAITER')")
    public ResponseEntity<ApiResponse<KitchenTicketItemResponse>> confirmManual(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @PathVariable UUID ticketItemId, @RequestParam KitchenItemStatus target) {
        UUID branch = BranchSecurityResolver.resolveBranchId(branchId);
        return ResponseEntity.ok(ApiResponse.success(
                kitchenTicketService.confirmManual(branch, ticketItemId, target, resolveActorName())));
    }

    @Operation(summary = "Hoàn tác trạng thái món khi chạm nhầm (Quick Undo)",
            description = "Cho phép Barista/Đầu bếp hoàn tác trạng thái vừa chạm nhầm trong vòng 30 giây.")
    @PostMapping("/items/{ticketItemId}/undo")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<UndoItemStatusResponse>> undoItemStatus(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @PathVariable UUID ticketItemId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        String actorName = resolveActorName();

        UndoItemStatusResponse response = kitchenTicketService.undoItemStatus(
                effectiveBranchId, ticketItemId, actorId, actorName);
        return ResponseEntity.ok(ApiResponse.success(response, response.getMessage()));
    }

    @Operation(summary = "Thu ngân / Phục vụ đánh dấu Đã phục vụ món (SERVED)",
            description = "Xác nhận trả đồ cho khách, kết thúc vòng đời chế biến của dòng món.")
    @PostMapping("/items/{ticketItemId}/serve")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<KitchenTicketItemResponse>> markItemServed(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @PathVariable UUID ticketItemId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        String actorName = resolveActorName();

        KitchenTicketItemResponse response = kitchenTicketService.markItemServed(
                effectiveBranchId, ticketItemId, actorId, actorName);
        return ResponseEntity.ok(ApiResponse.success(response, "Đã đánh dấu phục vụ món cho khách"));
    }

    @Operation(summary = "Thu ngân / Phục vụ đánh dấu Đã phục vụ toàn bộ phiếu (SERVED)",
            description = "Đánh dấu phục vụ toàn bộ các món trong phiếu.")
    @PostMapping("/tickets/{ticketId}/serve")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'WAITER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<KitchenTicketResponse>> markTicketServed(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @PathVariable UUID ticketId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        String actorName = resolveActorName();

        KitchenTicketResponse response = kitchenTicketService.markTicketServed(
                effectiveBranchId, ticketId, actorId, actorName);
        return ResponseEntity.ok(ApiResponse.success(response, "Đã đánh dấu phục vụ toàn bộ phiếu cho khách"));
    }

    @Operation(summary = "In phiếu chế biến ESC/POS (US-31)",
            description = "Sinh nội dung phiếu in và lệnh ESC/POS (Base64) cho máy in nhiệt tại trạm bếp/bar.")
    @GetMapping(value = "/tickets/{ticketId}/print", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER')")
    public ResponseEntity<ApiResponse<PrintTicketResponse>> printTicket(
            @PathVariable("ticketId") UUID ticketId,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestParam(value = "reprint", required = false, defaultValue = "false") boolean reprint) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        PrintTicketResponse response = kitchenTicketService.printTicket(effectiveBranchId, ticketId, reprint);
        return ResponseEntity.ok(ApiResponse.success(response, "Tạo phiếu in chế biến thành công"));
    }

    @Operation(summary = "Tạo lệnh in phiếu chế biến vào hàng đợi Print Hub (US-31)",
            description = "Tự động nhận diện BẢN IN LẠI, ghi Print Audit Log, chọn đúng máy in"
                    + " khu vực 58/80mm và đẩy WebSocket tới máy in.")
    @PostMapping(value = "/tickets/{ticketId}/print", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> enqueueKitchenTicketPrint(
            @PathVariable("ticketId") UUID ticketId,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @RequestBody(required = false) PrintTicketJobRequest request) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        UUID printerId = request != null ? request.printerId() : null;
        String reason = request != null ? request.reason() : null;
        PrintJobResponse job = printJobService.createKitchenTicketPrintJob(
                effectiveBranchId, ticketId, printerId, reason, actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(job, "Đã tạo lệnh in phiếu chế biến vào hàng đợi"));
    }

    @Operation(summary = "In tem ly tách theo từng ly (US-31 Cup Labels)",
            description = "Tự động tách mỗi ly đồ uống thành 1 tem riêng (1/N, 2/N...) dạng TSPL/ESC-POS/HTML gửi tới máy in tem ly.")
    @PostMapping(value = "/tickets/{ticketId}/print-labels", produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN', 'CASHIER')")
    public ResponseEntity<ApiResponse<PrintJobResponse>> enqueueCupLabelsPrint(
            @PathVariable("ticketId") UUID ticketId,
            @RequestParam(value = "branchId", required = false) UUID branchId,
            @RequestHeader(value = "X-Branch-Id", required = false) UUID headerBranchId,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @RequestBody(required = false) PrintTicketJobRequest request) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId != null ? branchId : headerBranchId);
        UUID printerId = request != null ? request.printerId() : null;
        String reason = request != null ? request.reason() : null;
        PrintJobResponse job = printJobService.createCupLabelPrintJob(
                effectiveBranchId, ticketId, printerId, reason, actorId, resolveActorName());
        return ResponseEntity.ok(ApiResponse.success(job, "Đã tạo lệnh in tem ly vào hàng đợi"));
    }

    @Operation(summary = "Thống kê tổng quan KDS theo chi nhánh",
            description = "Cung cấp số lượng vé chờ, đang làm, sẵn sàng, số vé quá hạn và thời gian chế biến trung bình.")
    @GetMapping("/metrics/summary")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    public ResponseEntity<ApiResponse<KitchenMetricsSummary>> getMetricsSummary(
            @RequestHeader(value = "X-Branch-Id", required = false) UUID branchId) {

        UUID effectiveBranchId = BranchSecurityResolver.resolveBranchId(branchId);
        KitchenMetricsSummary summary = kitchenTicketService.getMetricsSummary(effectiveBranchId);
        return ResponseEntity.ok(ApiResponse.success(summary, "Lấy số liệu thống kê KDS thành công"));
    }

    private String resolveActorName() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return (auth != null && auth.getName() != null) ? auth.getName() : "Staff";
    }
}
