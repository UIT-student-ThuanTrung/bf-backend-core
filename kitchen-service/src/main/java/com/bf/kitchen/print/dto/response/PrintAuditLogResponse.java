package com.bf.kitchen.print.dto.response;

import com.bf.kitchen.print.entity.PrintAuditLog;
import com.bf.kitchen.print.enums.PrintAuditAction;
import com.bf.kitchen.print.enums.PrintDocumentType;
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
public class PrintAuditLogResponse {
    private UUID id;
    private UUID printJobId;
    private UUID printerId;
    private PrintDocumentType documentType;
    private UUID referenceId;
    private PrintAuditAction action;
    private int copyNumber;
    private UUID actorId;
    private String actorName;
    private String reason;
    private String metadataJson;
    private Instant createdAt;

    public static PrintAuditLogResponse from(PrintAuditLog log) {
        return PrintAuditLogResponse.builder()
                .id(log.getId())
                .printJobId(log.getPrintJobId())
                .printerId(log.getPrinterId())
                .documentType(log.getDocumentType())
                .referenceId(log.getReferenceId())
                .action(log.getAction())
                .copyNumber(log.getCopyNumber())
                .actorId(log.getActorId())
                .actorName(log.getActorName())
                .reason(log.getReason())
                .metadataJson(log.getMetadataJson())
                .createdAt(log.getCreatedAt())
                .build();
    }
}
