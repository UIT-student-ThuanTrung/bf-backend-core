package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import com.bf.order.domain.SentItemChange.Reason;
import com.bf.order.service.CancellationReport;
import com.bf.order.service.CancellationReport.CancellationPage;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.UUID;

@RestController
public class CancellationReportController {
    private final CancellationReport report;

    public CancellationReportController(CancellationReport report) {
        this.report = report;
    }

    @GetMapping("/api/v1/orders/cancellations")
    public ApiResponse<CancellationPage> listCancelledLines(
            @RequestParam(required = false) UUID actor,
            @RequestParam(required = false) Reason reason,
            @RequestParam(required = false) Instant from,
            @RequestParam(required = false) Instant to,
            @RequestParam(defaultValue = "0") int page) {
        return ApiResponse.success(report.list(actor, reason, from, to, page));
    }
}
