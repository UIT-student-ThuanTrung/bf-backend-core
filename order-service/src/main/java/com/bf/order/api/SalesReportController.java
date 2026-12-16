package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import com.bf.order.service.SalesReport;
import com.bf.order.service.SalesReport.SalesSummary;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
public class SalesReportController {
    private final SalesReport report;

    public SalesReportController(SalesReport report) {
        this.report = report;
    }

    @GetMapping("/api/v1/orders/sales-report")
    public ApiResponse<SalesSummary> salesReport(@RequestParam LocalDate from, @RequestParam LocalDate to) {
        return ApiResponse.success(report.read(from, to));
    }
}
