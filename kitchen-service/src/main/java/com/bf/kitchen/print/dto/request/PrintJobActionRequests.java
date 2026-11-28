package com.bf.kitchen.print.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import java.util.UUID;

public final class PrintJobActionRequests {

    private PrintJobActionRequests() {}

    public record ClaimPrintJobRequest(
            @NotBlank(message = "deviceId is required")
            @Size(max = 100)
            String deviceId
    ) {}

    public record FailPrintJobRequest(
            @NotBlank(message = "errorCode is required")
            @Size(max = 60)
            String errorCode,

            @Size(max = 255)
            String errorMessage
    ) {}

    public record ReroutePrintJobRequest(
            UUID targetPrinterId,

            @Size(max = 255)
            String reason
    ) {}

    public record PrintTicketJobRequest(
            UUID printerId,
            @Size(max = 255)
            String reason
    ) {}

    public record OpenCashDrawerRequest(
            UUID printerId,
            @NotBlank(message = "Reason for opening cash drawer is required")
            @Size(max = 255)
            String reason
    ) {}
}
