package com.bf.kitchen.print.dto.request;

import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrinterConnectionType;
import com.bf.kitchen.print.enums.PrinterProtocol;
import com.bf.kitchen.print.enums.PrinterRole;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record CreateBranchPrinterRequest(
        @NotBlank(message = "Printer name is required")
        @Size(max = 60, message = "Printer name must not exceed 60 characters")
        String name,

        @NotNull(message = "Printer role is required")
        PrinterRole role,

        UUID prepAreaId,

        @NotNull(message = "Connection type is required")
        PrinterConnectionType connectionType,

        @Size(max = 45)
        String ipAddress,

        @Min(1) @Max(65535)
        Integer port,

        @Size(max = 120)
        String deviceIdentifier,

        PaperWidth paperWidth,

        PrinterProtocol commandProtocol,

        Boolean cashDrawerEnabled,

        @Min(1) @Max(5)
        Integer defaultCopies,

        UUID fallbackPrinterId,

        Boolean autoFailover
) {}
