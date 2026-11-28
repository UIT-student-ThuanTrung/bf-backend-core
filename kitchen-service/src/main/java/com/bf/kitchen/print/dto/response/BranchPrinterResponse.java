package com.bf.kitchen.print.dto.response;

import com.bf.kitchen.print.entity.BranchPrinter;
import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrinterConnectionType;
import com.bf.kitchen.print.enums.PrinterHealthStatus;
import com.bf.kitchen.print.enums.PrinterProtocol;
import com.bf.kitchen.print.enums.PrinterRole;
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
public class BranchPrinterResponse {
    private UUID id;
    private UUID tenantId;
    private UUID branchId;
    private String name;
    private PrinterRole role;
    private UUID prepAreaId;
    private PrinterConnectionType connectionType;
    private String ipAddress;
    private Integer port;
    private String deviceIdentifier;
    private PaperWidth paperWidth;
    private PrinterProtocol commandProtocol;
    private boolean cashDrawerEnabled;
    private int defaultCopies;
    private UUID fallbackPrinterId;
    private boolean autoFailover;
    private PrinterHealthStatus healthStatus;
    private Instant lastErrorAt;
    private String lastErrorMessage;
    private boolean active;
    private Instant createdAt;
    private Instant updatedAt;

    public static BranchPrinterResponse from(BranchPrinter p) {
        return BranchPrinterResponse.builder()
                .id(p.getId())
                .tenantId(p.getTenantId())
                .branchId(p.getBranchId())
                .name(p.getName())
                .role(p.getRole())
                .prepAreaId(p.getPrepAreaId())
                .connectionType(p.getConnectionType())
                .ipAddress(p.getIpAddress())
                .port(p.getPort())
                .deviceIdentifier(p.getDeviceIdentifier())
                .paperWidth(p.getPaperWidth())
                .commandProtocol(p.getCommandProtocol())
                .cashDrawerEnabled(p.isCashDrawerEnabled())
                .defaultCopies(p.getDefaultCopies())
                .fallbackPrinterId(p.getFallbackPrinterId())
                .autoFailover(p.isAutoFailover())
                .healthStatus(p.getHealthStatus())
                .lastErrorAt(p.getLastErrorAt())
                .lastErrorMessage(p.getLastErrorMessage())
                .active(p.isActive())
                .createdAt(p.getCreatedAt())
                .updatedAt(p.getUpdatedAt())
                .build();
    }
}
