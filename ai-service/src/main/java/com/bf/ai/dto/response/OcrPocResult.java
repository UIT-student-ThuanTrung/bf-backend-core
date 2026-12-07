package com.bf.ai.dto.response;

import com.bf.ai.ocr.OcrModels.RawBillExtraction;
import com.bf.ai.ocr.OcrModels.ValidationSummary;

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
