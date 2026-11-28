package com.bf.ai.ocr;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

public final class OcrModels {
    private OcrModels() {}

    public enum IssueSeverity {
        INFO, WARNING, ERROR
    }

    public record RawBillLine(
            String rawName,
            String purchaseUnit,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal lineTotal,
            BigDecimal confidence,
            String note
    ) {}

    public record RawBillExtraction(
            String supplierName,
            String supplierPhone,
            String supplierTaxCode,
            String invoiceNumber,
            String invoiceDate,
            String currency,
            BigDecimal subtotal,
            BigDecimal discount,
            BigDecimal vatAmount,
            BigDecimal totalAmount,
            String paymentHint,
            String notes,
            List<RawBillLine> lines
    ) {
        public List<RawBillLine> safeLines() {
            return lines == null ? List.of() : lines;
        }
    }

    public record MathIssue(
            String code,
            IssueSeverity severity,
            Integer lineIndex,
            String message
    ) {}

    public record ValidatedLine(
            int lineIndex,
            String rawName,
            String rawUnit,
            String normalizedUnit,
            BigDecimal quantity,
            BigDecimal unitPrice,
            boolean unitPriceInferred,
            BigDecimal lineTotal,
            boolean lineTotalInferred,
            BigDecimal confidence,
            String note,
            List<MathIssue> issues
    ) {}

    public record ValidationSummary(
            List<ValidatedLine> lines,
            List<MathIssue> issues,
            BigDecimal computedLinesTotal,
            BigDecimal expectedInvoiceTotal,
            boolean mathValid
    ) {}

    public record ProcessedImage(
            String contentType,
            String sha256,
            int originalBytes,
            int processedBytes,
            int originalWidth,
            int originalHeight,
            int processedWidth,
            int processedHeight,
            boolean resized,
            byte[] processedContent
    ) {}

    public record ProviderRawResult(
            String model,
            String pipelineMode,
            long latencyMs,
            String rawModelContent,
            RawBillExtraction extraction
    ) {}

    public record OcrPocResult(
            String model,
            String pipelineMode,
            String imageSha256,
            int originalBytes,
            int processedBytes,
            int originalWidth,
            int originalHeight,
            int processedWidth,
            int processedHeight,
            boolean resized,
            long latencyMs,
            long llmLatencyMs,
            RawBillExtraction extraction,
            ValidationSummary validation,
            String rawModelContent
    ) {}

    public record GeminiHealth(
            boolean apiKeyConfigured,
            String baseUrl,
            String model,
            String error
    ) {}

    public record ExpectedBillLine(
            String rawName,
            BigDecimal quantity,
            BigDecimal unitPrice,
            BigDecimal lineTotal
    ) {}

    public record ExpectedBillGroundTruth(
            String supplierName,
            BigDecimal totalAmount,
            List<ExpectedBillLine> lines
    ) {}

    public record GroundTruthComparison(
            boolean totalMatched,
            boolean lineCountMatched,
            int expectedLineCount,
            int extractedLineCount,
            int matchedQuantityCount,
            int matchedLineTotalCount
    ) {}

    public record BenchmarkCaseResult(
            String fileName,
            boolean success,
            String error,
            long latencyMs,
            int extractedLineCount,
            boolean mathValid,
            int warningCount,
            int errorCount,
            BigDecimal extractedTotal,
            GroundTruthComparison groundTruthComparison,
            OcrPocResult detail
    ) {}

    public record BenchmarkReport(
            Instant generatedAt,
            String folderPath,
            String model,
            int totalFiles,
            int succeededFiles,
            int failedFiles,
            int mathValidFiles,
            double successRatePercent,
            double mathValidRatePercent,
            long avgLatencyMs,
            long p50LatencyMs,
            long p95LatencyMs,
            long maxLatencyMs,
            Integer groundTruthFiles,
            Double totalAmountAccuracyPercent,
            Double lineCountAccuracyPercent,
            List<BenchmarkCaseResult> cases
    ) {}
}
