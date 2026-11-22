package com.bf.kitchen.print.dto.request;

import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.formatter.PrintRenderModel;
import jakarta.validation.constraints.NotNull;

import java.util.UUID;

public record InternalCreateOrderPrintJobRequest(
        @NotNull PrintDocumentType documentType,
        @NotNull UUID orderId,
        UUID printerId,
        boolean hasCashPayment,
        boolean forceReprintFlag,
        String reprintReason,
        UUID requestedBy,
        String actorName,
        @NotNull PrintRenderModel renderModel
) {}
