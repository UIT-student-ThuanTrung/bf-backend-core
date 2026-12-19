package com.bf.kitchen.print.service.impl;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ConflictException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.print.dto.request.InternalCreateOrderPrintJobRequest;
import com.bf.kitchen.print.dto.response.PrintAuditLogResponse;
import com.bf.kitchen.print.dto.response.PrintJobResponse;
import com.bf.kitchen.print.entity.BranchPrinter;
import com.bf.kitchen.print.entity.PrintAuditLog;
import com.bf.kitchen.print.entity.PrintJob;
import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrintAuditAction;
import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.enums.PrintJobStatus;
import com.bf.kitchen.print.enums.PrinterHealthStatus;
import com.bf.kitchen.print.enums.PrinterProtocol;
import com.bf.kitchen.print.enums.PrinterRole;
import com.bf.kitchen.print.formatter.PrintRenderModel;
import com.bf.kitchen.print.formatter.ThermalPrintFormatter;
import com.bf.kitchen.print.repository.BranchPrinterRepository;
import com.bf.kitchen.print.repository.PrintAuditLogRepository;
import com.bf.kitchen.print.repository.PrintJobRepository;
import com.bf.kitchen.print.service.BranchPrinterService;
import com.bf.kitchen.print.service.PrintDispatchLockService;
import com.bf.kitchen.print.service.PrintJobService;
import com.bf.kitchen.repository.KitchenTicketItemRepository;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class PrintJobServiceImpl implements PrintJobService {

    private static final UUID SYSTEM_ACTOR_ID = UUID.fromString("00000000-0000-0000-0000-000000000000");

    private final PrintJobRepository printJobRepository;
    private final PrintAuditLogRepository auditLogRepository;
    private final BranchPrinterRepository printerRepository;
    private final BranchPrinterService branchPrinterService;
    private final KitchenTicketRepository ticketRepository;
    private final KitchenTicketItemRepository ticketItemRepository;
    private final ThermalPrintFormatter formatter;
    private final PrintDispatchLockService dispatchLockService;
    private final KitchenEventPublisher eventPublisher;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @Value("${kitchen.print.default-store-name:NHÀ HÀNG FN&B}")
    private String defaultStoreName;

    @Override
    @Transactional
    public PrintJobResponse createKitchenTicketPrintJob(
            UUID branchId, UUID ticketId, UUID explicitPrinterId, String reason, UUID actorId, String actorName) {

        KitchenTicket ticket = ticketRepository.findByIdAndBranchId(ticketId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));
        List<KitchenTicketItem> items = ticketItemRepository.findByBranchIdAndTicketId(branchId, ticketId);

        UUID prepAreaId = ticket.getPrepArea() != null ? ticket.getPrepArea().getId() : null;
        UUID stationPrinterId = ticket.getPrepArea() == null ? null : ticket.getPrepArea().getPrinterId();
        BranchPrinter printer = branchPrinterService
                .resolveTargetPrinter(branchId, explicitPrinterId != null ? explicitPrinterId : stationPrinterId,
                        PrinterRole.KITCHEN, prepAreaId)
                .or(() -> explicitPrinterId == null && stationPrinterId != null
                        ? branchPrinterService.resolveTargetPrinter(branchId, null, PrinterRole.KITCHEN, prepAreaId)
                        : Optional.empty())
                .or(() -> branchPrinterService.resolveTargetPrinter(branchId, null, PrinterRole.BAR, prepAreaId))
                .orElse(null);

        // Tự động phát hiện BẢN IN LẠI dựa trên các lệnh đã in thành công trước đó
        long priorPrinted = printJobRepository.countByBranchIdAndDocumentTypeAndReferenceIdAndStatus(
                branchId, PrintDocumentType.KITCHEN_TICKET, ticketId, PrintJobStatus.PRINTED);
        int copyNumber = (int) priorPrinted + 1;
        boolean isReprint = priorPrinted > 0;

        Instant now = Instant.now();
        ticket.setPrintedAt(now);
        ticketRepository.save(ticket);

        PrintRenderModel model = PrintRenderModel.builder()
                .documentType(PrintDocumentType.KITCHEN_TICKET)
                .orderId(ticket.getOrderId())
                .ticketId(ticket.getId())
                .orderCode("ORD-" + ticket.getOrderId().toString().substring(0, 8).toUpperCase(Locale.ROOT))
                .ticketNumber(ticket.getTicketNumber())
                .orderType(ticket.getOrderType().name())
                .tableName(ticket.getTableName())
                .queueNo(ticket.getQueueNo())
                .prepAreaName(ticket.getPrepArea() != null ? ticket.getPrepArea().getAreaName() : "KHU CHE BIEN")
                .reprint(isReprint)
                .copyNumber(copyNumber)
                .openCashDrawer(false)
                .printedAt(now)
                .items(items.stream()
                        .filter(i -> i.getStatus() != KitchenItemStatus.CANCELLED)
                        .map(i -> PrintRenderModel.PrintLineItem.builder()
                                .productName(i.getProductName())
                                .variantName(i.getVariantName())
                                .quantity(i.getQuantity())
                                .optionsSummary(i.getOptionsSummary())
                                .note(i.getNote())
                                .build())
                        .toList())
                .build();

        return persistAndDispatchJob(branchId, ticket.getTenantId(), printer, model,
                ticketId, ticket.getOrderId(), isReprint, copyNumber, false, reason, actorId, actorName);
    }

    @Override
    @Transactional
    public PrintJobResponse createCupLabelPrintJob(
            UUID branchId, UUID ticketId, UUID explicitPrinterId, String reason, UUID actorId, String actorName) {

        KitchenTicket ticket = ticketRepository.findByIdAndBranchId(ticketId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Kitchen ticket not found: " + ticketId));
        List<KitchenTicketItem> items = ticketItemRepository.findByBranchIdAndTicketId(branchId, ticketId);

        UUID prepAreaId = ticket.getPrepArea() != null ? ticket.getPrepArea().getId() : null;
        BranchPrinter printer = branchPrinterService
                .resolveTargetPrinter(branchId, explicitPrinterId, PrinterRole.CUP_LABEL, prepAreaId)
                .or(() -> branchPrinterService.resolveTargetPrinter(branchId, null, PrinterRole.BAR, prepAreaId))
                .orElse(null);

        long priorPrinted = printJobRepository.countByBranchIdAndDocumentTypeAndReferenceIdAndStatus(
                branchId, PrintDocumentType.CUP_LABEL, ticketId, PrintJobStatus.PRINTED);
        int copyNumber = (int) priorPrinted + 1;
        boolean isReprint = priorPrinted > 0;

        PrintRenderModel model = PrintRenderModel.builder()
                .documentType(PrintDocumentType.CUP_LABEL)
                .orderId(ticket.getOrderId())
                .ticketId(ticket.getId())
                .orderCode("ORD-" + ticket.getOrderId().toString().substring(0, 8).toUpperCase(Locale.ROOT))
                .ticketNumber(ticket.getTicketNumber())
                .orderType(ticket.getOrderType().name())
                .tableName(ticket.getTableName())
                .queueNo(ticket.getQueueNo())
                .prepAreaName(ticket.getPrepArea() != null ? ticket.getPrepArea().getAreaName() : "QUAY BAR")
                .reprint(isReprint)
                .copyNumber(copyNumber)
                .openCashDrawer(false)
                .printedAt(Instant.now())
                .items(items.stream()
                        .filter(i -> i.getStatus() != KitchenItemStatus.CANCELLED)
                        .map(i -> PrintRenderModel.PrintLineItem.builder()
                                .productName(i.getProductName())
                                .variantName(i.getVariantName())
                                .quantity(i.getQuantity())
                                .optionsSummary(i.getOptionsSummary())
                                .note(i.getNote())
                                .build())
                        .toList())
                .build();

        return persistAndDispatchJob(branchId, ticket.getTenantId(), printer, model,
                ticketId, ticket.getOrderId(), isReprint, copyNumber, false, reason, actorId, actorName);
    }

    @Override
    @Transactional
    public PrintJobResponse createOrderDocumentPrintJob(UUID branchId, InternalCreateOrderPrintJobRequest request) {
        if (request.documentType() != PrintDocumentType.PRE_BILL && request.documentType() != PrintDocumentType.RECEIPT) {
            throw new BadRequestException("Order print job only supports PRE_BILL or RECEIPT");
        }

        BranchPrinter printer = branchPrinterService
                .resolveTargetPrinter(branchId, request.printerId(), PrinterRole.CASHIER_RECEIPT, null)
                .orElse(null);

        long priorPrinted = printJobRepository.countByBranchIdAndDocumentTypeAndReferenceIdAndStatus(
                branchId, request.documentType(), request.orderId(), PrintJobStatus.PRINTED);
        boolean isReprint = priorPrinted > 0 || request.forceReprintFlag();
        int copyNumber = isReprint ? Math.max(2, (int) priorPrinted + 1) : 1;

        // Két tiền chỉ mở khi: (1) RECEIPT, (2) thanh toán tiền mặt, (3) KHÔNG phải bản in lại, (4) máy in bật cashDrawer
        boolean printerAllowsDrawer = printer == null || printer.isCashDrawerEnabled();
        boolean openCashDrawer = request.documentType() == PrintDocumentType.RECEIPT
                && request.hasCashPayment()
                && !isReprint
                && printerAllowsDrawer;

        PrintRenderModel model = request.renderModel();
        model.setDocumentType(request.documentType());
        model.setOrderId(request.orderId());
        model.setReprint(isReprint);
        model.setCopyNumber(copyNumber);
        model.setOpenCashDrawer(openCashDrawer);
        if (model.getStoreName() == null || model.getStoreName().isBlank()) {
            model.setStoreName(defaultStoreName);
        }
        if (model.getPrintedAt() == null) {
            model.setPrintedAt(Instant.now());
        }

        UUID tenantId = TenantContextHolder.getTenantId();
        if (tenantId == null && printer != null) {
            tenantId = printer.getTenantId();
        }

        return persistAndDispatchJob(branchId, tenantId, printer, model,
                request.orderId(), request.orderId(), isReprint, copyNumber, openCashDrawer,
                request.reprintReason(), request.requestedBy(), request.actorName());
    }

    @Override
    @Transactional
    public PrintJobResponse openCashDrawer(UUID branchId, UUID explicitPrinterId, String reason, UUID actorId, String actorName) {
        BranchPrinter printer = branchPrinterService
                .resolveTargetPrinter(branchId, explicitPrinterId, PrinterRole.CASHIER_RECEIPT, null)
                .orElseThrow(() -> new ResourceNotFoundException("Không tìm thấy máy in quầy thu ngân để mở két tiền"));

        if (!printer.isCashDrawerEnabled()) {
            throw new BadRequestException("Máy in '" + printer.getName() + "' chưa bật kết nối két tiền (cashDrawerEnabled=false)");
        }

        PrintRenderModel model = PrintRenderModel.builder()
                .documentType(PrintDocumentType.CASH_DRAWER)
                .printerName(printer.getName())
                .openCashDrawer(true)
                .printedAt(Instant.now())
                .build();

        UUID tenantId = TenantContextHolder.getTenantId() != null ? TenantContextHolder.getTenantId() : printer.getTenantId();
        PrintJobResponse response = persistAndDispatchJob(branchId, tenantId, printer, model,
                printer.getId(), null, false, 1, true, reason, actorId, actorName);

        recordAudit(tenantId, branchId, response.getId(), printer.getId(), PrintDocumentType.CASH_DRAWER,
                printer.getId(), PrintAuditAction.DRAWER_OPENED, 1, actorId, actorName, reason, null);
        return response;
    }

    @Override
    @Transactional
    public PrintJobResponse createTestPrintJob(UUID branchId, UUID printerId, UUID actorId, String actorName) {
        BranchPrinter printer = printerRepository.findByIdAndBranchIdAndActiveTrue(printerId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Branch printer not found: " + printerId));

        String connSummary = printer.getConnectionType().name() + " "
                + (printer.getIpAddress() != null ? printer.getIpAddress() + ":" + printer.getPort()
                : (printer.getDeviceIdentifier() != null ? printer.getDeviceIdentifier() : ""));

        PrintRenderModel model = PrintRenderModel.builder()
                .documentType(PrintDocumentType.TEST_PAGE)
                .printerName(printer.getName())
                .connectionSummary(connSummary.trim())
                .printedAt(Instant.now())
                .build();

        UUID tenantId = TenantContextHolder.getTenantId() != null ? TenantContextHolder.getTenantId() : printer.getTenantId();
        return persistAndDispatchJob(branchId, tenantId, printer, model,
                printer.getId(), null, false, 1, false, "Test printer connection", actorId, actorName);
    }

    @Override
    @Transactional
    public PrintJobResponse claimJob(UUID branchId, UUID jobId, String deviceId, UUID actorId, String actorName) {
        PrintJob job = printJobRepository.findByIdAndBranchId(jobId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Print job not found: " + jobId));

        if (job.getStatus() != PrintJobStatus.QUEUED && job.getStatus() != PrintJobStatus.DISPATCHING) {
            throw new ConflictException("Print job cannot be claimed in status: " + job.getStatus());
        }
        if (!dispatchLockService.tryClaim(job.getTenantId(), jobId, deviceId)) {
            throw new ConflictException("Print job is currently claimed by another POS/Bridge device");
        }

        job.setStatus(PrintJobStatus.DISPATCHING);
        job.setClaimedByDevice(deviceId.trim());
        job.setDispatchedAt(Instant.now());
        PrintJob saved = printJobRepository.save(job);

        recordAudit(saved.getTenantId(), branchId, saved.getId(), saved.getPrinterId(),
                saved.getDocumentType(), saved.getReferenceId(), PrintAuditAction.CLAIMED,
                saved.getCopyNumber(), actorId, actorName, "Claimed by device " + deviceId, null);

        return toResponse(branchId, saved);
    }

    @Override
    @Transactional
    public PrintJobResponse acknowledgeJob(UUID branchId, UUID jobId, UUID actorId, String actorName) {
        PrintJob job = printJobRepository.findByIdAndBranchId(jobId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Print job not found: " + jobId));

        Instant now = Instant.now();
        job.setStatus(PrintJobStatus.PRINTED);
        job.setPrintedAt(now);
        job.setErrorCode(null);
        job.setErrorMessage(null);
        PrintJob saved = printJobRepository.save(job);
        dispatchLockService.release(saved.getTenantId(), jobId);

        if (saved.getPrinterId() != null) {
            printerRepository.findByIdAndBranchId(saved.getPrinterId(), branchId).ifPresent(printer -> {
                printer.setHealthStatus(PrinterHealthStatus.ONLINE);
                printer.setLastErrorMessage(null);
                printerRepository.save(printer);
            });
        }

        PrintAuditAction action = saved.isReprint() ? PrintAuditAction.REPRINTED : PrintAuditAction.PRINTED;
        recordAudit(saved.getTenantId(), branchId, saved.getId(), saved.getPrinterId(),
                saved.getDocumentType(), saved.getReferenceId(), action,
                saved.getCopyNumber(), actorId, actorName, saved.getReprintReason(), null);

        return toResponse(branchId, saved);
    }

    @Override
    @Transactional
    public PrintJobResponse failJob(
            UUID branchId, UUID jobId, String errorCode, String errorMessage, UUID actorId, String actorName) {

        PrintJob job = printJobRepository.findByIdAndBranchId(jobId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Print job not found: " + jobId));

        Instant now = Instant.now();
        job.setStatus(PrintJobStatus.FAILED);
        job.setRetryCount(job.getRetryCount() + 1);
        job.setErrorCode(errorCode);
        job.setErrorMessage(errorMessage);
        PrintJob saved = printJobRepository.save(job);
        dispatchLockService.release(saved.getTenantId(), jobId);

        BranchPrinter failedPrinter = saved.getPrinterId() != null
                ? printerRepository.findByIdAndBranchId(saved.getPrinterId(), branchId).orElse(null)
                : null;

        if (failedPrinter != null) {
            failedPrinter.setHealthStatus(mapErrorCodeToHealth(errorCode));
            failedPrinter.setLastErrorAt(now);
            failedPrinter.setLastErrorMessage(errorMessage != null ? errorMessage : errorCode);
            printerRepository.save(failedPrinter);
        }

        recordAudit(saved.getTenantId(), branchId, saved.getId(), saved.getPrinterId(),
                saved.getDocumentType(), saved.getReferenceId(), PrintAuditAction.FAILED,
                saved.getCopyNumber(), actorId, actorName, errorCode + ": " + errorMessage, null);

        // Bắn cảnh báo lỗi máy in về Web POS kèm gợi ý máy in dự phòng
        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType(KitchenEventPublisher.EVENT_PRINT_JOB_FAILED)
                .tenantId(saved.getTenantId())
                .branchId(branchId)
                .orderId(saved.getOrderId())
                .printJobId(saved.getId())
                .printerId(saved.getPrinterId())
                .fallbackPrinterId(failedPrinter != null ? failedPrinter.getFallbackPrinterId() : null)
                .printDocumentType(saved.getDocumentType().name())
                .printErrorCode(errorCode)
                .hasSoundAlert(true)
                .message("Lỗi máy in " + (failedPrinter != null ? failedPrinter.getName() : "")
                        + " (" + errorCode + ") — lệnh in được giữ trong hàng đợi!")
                .build());

        // Tự động chuyển sang máy dự phòng nếu máy in bật autoFailover
        if (failedPrinter != null && failedPrinter.isAutoFailover() && failedPrinter.getFallbackPrinterId() != null) {
            return rerouteJob(branchId, saved.getId(), failedPrinter.getFallbackPrinterId(),
                    "Auto-failover due to " + errorCode, actorId, actorName);
        }

        return PrintJobResponse.from(saved, failedPrinter);
    }

    @Override
    @Transactional
    public PrintJobResponse retryJob(UUID branchId, UUID jobId, UUID actorId, String actorName) {
        PrintJob job = printJobRepository.findByIdAndBranchId(jobId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Print job not found: " + jobId));

        if (job.getStatus() != PrintJobStatus.FAILED) {
            throw new BadRequestException("Chỉ có thể thử lại lệnh in đang ở trạng thái FAILED");
        }

        job.setStatus(PrintJobStatus.QUEUED);
        job.setErrorCode(null);
        job.setErrorMessage(null);
        job.setClaimedByDevice(null);
        PrintJob saved = printJobRepository.save(job);

        recordAudit(saved.getTenantId(), branchId, saved.getId(), saved.getPrinterId(),
                saved.getDocumentType(), saved.getReferenceId(), PrintAuditAction.RETRIED,
                saved.getCopyNumber(), actorId, actorName, "Retry failed job", null);

        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType(KitchenEventPublisher.EVENT_PRINT_JOB_RETRIED)
                .tenantId(saved.getTenantId())
                .branchId(branchId)
                .orderId(saved.getOrderId())
                .printJobId(saved.getId())
                .printerId(saved.getPrinterId())
                .printDocumentType(saved.getDocumentType().name())
                .hasSoundAlert(false)
                .message("Đang thử in lại lệnh " + saved.getDocumentType().name())
                .build());

        return toResponse(branchId, saved);
    }

    @Override
    @Transactional
    public PrintJobResponse rerouteJob(
            UUID branchId, UUID jobId, UUID targetPrinterId, String reason, UUID actorId, String actorName) {

        PrintJob failedJob = printJobRepository.findByIdAndBranchId(jobId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Print job not found: " + jobId));

        if (failedJob.getStatus() != PrintJobStatus.FAILED && failedJob.getStatus() != PrintJobStatus.QUEUED) {
            throw new BadRequestException("Chỉ có thể chuyển máy in dự phòng cho lệnh FAILED hoặc QUEUED");
        }

        UUID resolvedTargetId = targetPrinterId;
        if (resolvedTargetId == null && failedJob.getPrinterId() != null) {
            resolvedTargetId = printerRepository.findByIdAndBranchId(failedJob.getPrinterId(), branchId)
                    .map(BranchPrinter::getFallbackPrinterId)
                    .orElse(null);
        }
        if (resolvedTargetId == null) {
            throw new BadRequestException("Chưa chọn máy in dự phòng và máy in gốc chưa cấu hình fallbackPrinterId");
        }

        final UUID finalTargetId = resolvedTargetId;
        BranchPrinter targetPrinter = printerRepository.findByIdAndBranchIdAndActiveTrue(finalTargetId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Fallback printer not found or inactive: " + finalTargetId));

        // Đánh dấu job cũ đã REROUTED
        failedJob.setStatus(PrintJobStatus.REROUTED);
        printJobRepository.save(failedJob);
        dispatchLockService.release(failedJob.getTenantId(), jobId);

        // Re-render lại theo khổ giấy (58mm/80mm) & giao thức của máy in dự phòng!
        PrintRenderModel model = deserializeRenderModel(failedJob);
        boolean openDrawer = failedJob.isOpenCashDrawer() && targetPrinter.isCashDrawerEnabled();
        if (model != null) {
            model.setOpenCashDrawer(openDrawer);
        }

        ThermalPrintFormatter.RenderedPrintPayload rerendered = model != null
                ? formatter.render(model, targetPrinter.getPaperWidth(), targetPrinter.getCommandProtocol())
                : new ThermalPrintFormatter.RenderedPrintPayload(
                        failedJob.getPlainTextContent(), failedJob.getHtmlContent(), failedJob.getRawCommandBase64(), 1);

        PrintJob reroutedJob = PrintJob.builder()
                .tenantId(failedJob.getTenantId())
                .branchId(branchId)
                .printerId(targetPrinter.getId())
                .originalPrinterId(failedJob.getOriginalPrinterId() != null ? failedJob.getOriginalPrinterId() : failedJob.getPrinterId())
                .documentType(failedJob.getDocumentType())
                .referenceId(failedJob.getReferenceId())
                .orderId(failedJob.getOrderId())
                .copyNumber(failedJob.getCopyNumber())
                .reprint(failedJob.isReprint())
                .openCashDrawer(openDrawer)
                .status(PrintJobStatus.QUEUED)
                .retryCount(failedJob.getRetryCount())
                .renderModelJson(failedJob.getRenderModelJson())
                .plainTextContent(rerendered.plainText())
                .htmlContent(rerendered.htmlContent())
                .rawCommandBase64(rerendered.rawCommandBase64())
                .requestedBy(actorId != null ? actorId : failedJob.getRequestedBy())
                .reprintReason(reason != null ? reason : "Chuyển sang máy in dự phòng " + targetPrinter.getName())
                .build();

        PrintJob savedNewJob = printJobRepository.save(reroutedJob);

        recordAudit(savedNewJob.getTenantId(), branchId, savedNewJob.getId(), targetPrinter.getId(),
                savedNewJob.getDocumentType(), savedNewJob.getReferenceId(), PrintAuditAction.REROUTED,
                savedNewJob.getCopyNumber(), actorId, actorName,
                "Rerouted from job " + failedJob.getId() + " to " + targetPrinter.getName()
                        + (reason != null ? " (" + reason + ")" : ""),
                null);

        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType(KitchenEventPublisher.EVENT_PRINT_JOB_REROUTED)
                .tenantId(savedNewJob.getTenantId())
                .branchId(branchId)
                .orderId(savedNewJob.getOrderId())
                .printJobId(savedNewJob.getId())
                .printerId(targetPrinter.getId())
                .printDocumentType(savedNewJob.getDocumentType().name())
                .hasSoundAlert(false)
                .message("Đã chuyển lệnh in sang máy in dự phòng " + targetPrinter.getName())
                .build());

        return PrintJobResponse.from(savedNewJob, targetPrinter);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PrintJobResponse> listJobs(
            UUID branchId, List<PrintJobStatus> statuses, UUID printerId, PrintDocumentType documentType, UUID orderId) {
        List<PrintJob> jobs = printJobRepository.findJobsWithFilter(branchId, statuses, printerId, documentType, orderId);
        Map<UUID, BranchPrinter> printerMap = printerRepository.findByBranchIdAndActiveTrueOrderByCreatedAtAsc(branchId)
                .stream()
                .collect(Collectors.toMap(BranchPrinter::getId, p -> p, (a, b) -> a));

        return jobs.stream()
                .map(j -> PrintJobResponse.from(j, j.getPrinterId() != null ? printerMap.get(j.getPrinterId()) : null))
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public PrintJobResponse getJobById(UUID branchId, UUID jobId) {
        PrintJob job = printJobRepository.findByIdAndBranchId(jobId, branchId)
                .orElseThrow(() -> new ResourceNotFoundException("Print job not found: " + jobId));
        return toResponse(branchId, job);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PrintAuditLogResponse> listAuditLogs(
            UUID branchId, PrintDocumentType documentType, PrintAuditAction action, UUID referenceId) {
        return auditLogRepository.findLogsWithFilter(branchId, documentType, action, referenceId)
                .stream()
                .map(PrintAuditLogResponse::from)
                .toList();
    }

    private PrintJobResponse persistAndDispatchJob(
            UUID branchId, UUID tenantId, BranchPrinter printer, PrintRenderModel model,
            UUID referenceId, UUID orderId, boolean isReprint, int copyNumber, boolean openCashDrawer,
            String reason, UUID actorId, String actorName) {

        PaperWidth width = printer != null ? printer.getPaperWidth()
                : (model.getDocumentType() == PrintDocumentType.CUP_LABEL ? PaperWidth.LABEL_40X30 : PaperWidth.MM_80);
        PrinterProtocol protocol = printer != null ? printer.getCommandProtocol()
                : (model.getDocumentType() == PrintDocumentType.CUP_LABEL ? PrinterProtocol.TSPL : PrinterProtocol.ESC_POS);

        ThermalPrintFormatter.RenderedPrintPayload rendered = formatter.render(model, width, protocol);

        String modelJson = null;
        try {
            modelJson = objectMapper.writeValueAsString(model);
        } catch (Exception ex) {
            log.warn("[PRINT JOB] Could not serialize render model: {}", ex.getMessage());
        }

        PrintJob job = PrintJob.builder()
                .tenantId(tenantId)
                .branchId(branchId)
                .printerId(printer != null ? printer.getId() : null)
                .originalPrinterId(printer != null ? printer.getId() : null)
                .documentType(model.getDocumentType())
                .referenceId(referenceId)
                .orderId(orderId)
                .copyNumber(copyNumber)
                .reprint(isReprint)
                .openCashDrawer(openCashDrawer)
                .status(PrintJobStatus.QUEUED)
                .retryCount(0)
                .renderModelJson(modelJson)
                .plainTextContent(rendered.plainText())
                .htmlContent(rendered.htmlContent())
                .rawCommandBase64(rendered.rawCommandBase64())
                .requestedBy(actorId != null ? actorId : SYSTEM_ACTOR_ID)
                .reprintReason(reason)
                .build();

        PrintJob saved = printJobRepository.save(job);

        PrintAuditAction auditAction = isReprint ? PrintAuditAction.REPRINTED : PrintAuditAction.CREATED;
        recordAudit(saved.getTenantId(), branchId, saved.getId(), saved.getPrinterId(),
                saved.getDocumentType(), referenceId, auditAction, copyNumber, actorId, actorName, reason, null);

        eventPublisher.publishEvent(KitchenRealtimeEvent.builder()
                .eventType(KitchenEventPublisher.EVENT_PRINT_JOB_CREATED)
                .tenantId(saved.getTenantId())
                .branchId(branchId)
                .orderId(orderId)
                .printJobId(saved.getId())
                .printerId(saved.getPrinterId())
                .fallbackPrinterId(printer != null ? printer.getFallbackPrinterId() : null)
                .printDocumentType(saved.getDocumentType().name())
                .hasSoundAlert(false)
                .message("Tạo lệnh in " + saved.getDocumentType().name() + (isReprint ? " (BẢN IN LẠI #" + copyNumber + ")" : ""))
                .build());

        return PrintJobResponse.from(saved, printer);
    }

    private void recordAudit(
            UUID tenantId, UUID branchId, UUID jobId, UUID printerId, PrintDocumentType docType,
            UUID referenceId, PrintAuditAction action, int copyNumber,
            UUID actorId, String actorName, String reason, String metadataJson) {
        PrintAuditLog logEntry = PrintAuditLog.builder()
                .tenantId(tenantId)
                .branchId(branchId)
                .printJobId(jobId)
                .printerId(printerId)
                .documentType(docType)
                .referenceId(referenceId)
                .action(action)
                .copyNumber(copyNumber)
                .actorId(actorId != null ? actorId : SYSTEM_ACTOR_ID)
                .actorName(actorName != null ? actorName : "Staff")
                .reason(reason)
                .metadataJson(metadataJson)
                .build();
        auditLogRepository.save(logEntry);
    }

    private PrintJobResponse toResponse(UUID branchId, PrintJob job) {
        BranchPrinter printer = job.getPrinterId() != null
                ? printerRepository.findByIdAndBranchId(job.getPrinterId(), branchId).orElse(null)
                : null;
        return PrintJobResponse.from(job, printer);
    }

    private PrintRenderModel deserializeRenderModel(PrintJob job) {
        if (job.getRenderModelJson() == null || job.getRenderModelJson().isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(job.getRenderModelJson(), PrintRenderModel.class);
        } catch (Exception ex) {
            log.warn("[PRINT JOB] Failed to deserialize render model for job {}: {}", job.getId(), ex.getMessage());
            return null;
        }
    }

    private PrinterHealthStatus mapErrorCodeToHealth(String errorCode) {
        if (errorCode == null) {
            return PrinterHealthStatus.ERROR;
        }
        String upper = errorCode.toUpperCase(Locale.ROOT);
        if (upper.contains("PAPER")) {
            return PrinterHealthStatus.PAPER_OUT;
        }
        if (upper.contains("COVER")) {
            return PrinterHealthStatus.COVER_OPEN;
        }
        if (upper.contains("OFFLINE") || upper.contains("TIMEOUT") || upper.contains("DISCONNECT")) {
            return PrinterHealthStatus.OFFLINE;
        }
        return PrinterHealthStatus.ERROR;
    }
}
