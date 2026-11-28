package com.bf.kitchen.print.dto.request;

import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrinterConnectionType;
import com.bf.kitchen.print.enums.PrinterProtocol;
import com.bf.kitchen.print.enums.PrinterRole;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public record UpdateBranchPrinterRequest(
        @Size(max = 60)
        String name,

        PrinterRole role,

        UUID prepAreaId,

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

        Boolean autoFailover,

        Boolean active
) {}
