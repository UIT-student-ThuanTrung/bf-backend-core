package com.bf.ai.dto.response;

import com.bf.ai.ocr.OcrModels.BenchmarkCaseResult;
import java.time.Instant;
import java.util.List;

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
