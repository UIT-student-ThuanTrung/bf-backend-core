package com.bf.kitchen.print.dto.response;

import com.bf.kitchen.print.entity.BranchPrinter;
import com.bf.kitchen.print.entity.PrintJob;
import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.enums.PrintJobStatus;
import com.bf.kitchen.print.enums.PrinterConnectionType;
import com.bf.kitchen.print.enums.PrinterProtocol;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.Instant;
import java.util.UUID;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class PrintJobResponse {
    private UUID id;
    private UUID tenantId;
    private UUID branchId;
    private UUID printerId;
    private String printerName;
    private PrinterConnectionType connectionType;
    private String ipAddress;
    private Integer port;
    private String deviceIdentifier;
    private PaperWidth paperWidth;
    private PrinterProtocol commandProtocol;
    private UUID fallbackPrinterId;
    private UUID originalPrinterId;
    private PrintDocumentType documentType;
    private UUID referenceId;
    private UUID orderId;
    private int copyNumber;
    private boolean reprint;
    private boolean openCashDrawer;
    private PrintJobStatus status;
    private int retryCount;
    private String errorCode;
    private String errorMessage;
    private String plainTextContent;
    private String htmlContent;
    private String rawCommandBase64;
    private UUID requestedBy;
    private String reprintReason;
    private String claimedByDevice;
    private Instant dispatchedAt;
    private Instant printedAt;
    private Instant createdAt;

    public static PrintJobResponse from(PrintJob job, BranchPrinter printer) {
        return PrintJobResponse.builder()
                .id(job.getId())
                .tenantId(job.getTenantId())
                .branchId(job.getBranchId())
                .printerId(job.getPrinterId())
                .printerName(printer != null ? printer.getName() : null)
                .connectionType(printer != null ? printer.getConnectionType() : null)
                .ipAddress(printer != null ? printer.getIpAddress() : null)
                .port(printer != null ? printer.getPort() : null)
                .deviceIdentifier(printer != null ? printer.getDeviceIdentifier() : null)
                .paperWidth(printer != null ? printer.getPaperWidth() : PaperWidth.MM_80)
                .commandProtocol(printer != null ? printer.getCommandProtocol() : PrinterProtocol.ESC_POS)
                .fallbackPrinterId(printer != null ? printer.getFallbackPrinterId() : null)
                .originalPrinterId(job.getOriginalPrinterId())
                .documentType(job.getDocumentType())
                .referenceId(job.getReferenceId())
                .orderId(job.getOrderId())
                .copyNumber(job.getCopyNumber())
                .reprint(job.isReprint())
                .openCashDrawer(job.isOpenCashDrawer())
                .status(job.getStatus())
                .retryCount(job.getRetryCount())
                .errorCode(job.getErrorCode())
                .errorMessage(job.getErrorMessage())
                .plainTextContent(job.getPlainTextContent())
                .htmlContent(job.getHtmlContent())
                .rawCommandBase64(job.getRawCommandBase64())
                .requestedBy(job.getRequestedBy())
                .reprintReason(job.getReprintReason())
                .claimedByDevice(job.getClaimedByDevice())
                .dispatchedAt(job.getDispatchedAt())
                .printedAt(job.getPrintedAt())
                .createdAt(job.getCreatedAt())
                .build();
    }
}
