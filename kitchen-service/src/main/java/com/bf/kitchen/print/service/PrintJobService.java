package com.bf.kitchen.print.service;

import com.bf.kitchen.print.dto.request.InternalCreateOrderPrintJobRequest;
import com.bf.kitchen.print.dto.response.PrintAuditLogResponse;
import com.bf.kitchen.print.dto.response.PrintJobResponse;
import com.bf.kitchen.print.enums.PrintAuditAction;
import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.enums.PrintJobStatus;

import java.util.List;
import java.util.UUID;

public interface PrintJobService {

    PrintJobResponse createKitchenTicketPrintJob(UUID branchId, UUID ticketId, UUID explicitPrinterId, String reason, UUID actorId, String actorName);

    PrintJobResponse createCupLabelPrintJob(UUID branchId, UUID ticketId, UUID explicitPrinterId, String reason, UUID actorId, String actorName);

    PrintJobResponse createOrderDocumentPrintJob(UUID branchId, InternalCreateOrderPrintJobRequest request);

    PrintJobResponse openCashDrawer(UUID branchId, UUID explicitPrinterId, String reason, UUID actorId, String actorName);

    PrintJobResponse createTestPrintJob(UUID branchId, UUID printerId, UUID actorId, String actorName);

    PrintJobResponse claimJob(UUID branchId, UUID jobId, String deviceId, UUID actorId, String actorName);

    PrintJobResponse acknowledgeJob(UUID branchId, UUID jobId, UUID actorId, String actorName);

    PrintJobResponse failJob(UUID branchId, UUID jobId, String errorCode, String errorMessage, UUID actorId, String actorName);

    PrintJobResponse retryJob(UUID branchId, UUID jobId, UUID actorId, String actorName);

    PrintJobResponse rerouteJob(UUID branchId, UUID jobId, UUID targetPrinterId, String reason, UUID actorId, String actorName);

    List<PrintJobResponse> listJobs(UUID branchId, List<PrintJobStatus> statuses, UUID printerId, PrintDocumentType documentType, UUID orderId);

    PrintJobResponse getJobById(UUID branchId, UUID jobId);

    List<PrintAuditLogResponse> listAuditLogs(UUID branchId, PrintDocumentType documentType, PrintAuditAction action, UUID referenceId);
}
