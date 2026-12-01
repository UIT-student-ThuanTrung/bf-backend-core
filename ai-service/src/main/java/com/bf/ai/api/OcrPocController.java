package com.bf.ai.api;

import com.bf.ai.dto.request.BenchmarkRequest;
import com.bf.ai.ocr.BillBenchmarkService;
import com.bf.ai.ocr.BillOcrPocService;
import com.bf.ai.ocr.OcrException;
import com.bf.ai.ocr.OcrModels.BenchmarkReport;
import com.bf.ai.ocr.OcrModels.GeminiHealth;
import com.bf.ai.ocr.OcrModels.OcrPocResult;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import java.io.IOException;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

@RestController
@Profile("local")
@RequestMapping("/api/v1/ai/poc")
@Tag(
        name = "Phase 0 - Bill OCR PoC",
        description = "Gemini OCR and benchmark for Vietnamese purchase invoices"
)
public class OcrPocController {

    private final BillOcrPocService pocService;
    private final BillBenchmarkService benchmarkService;

    public OcrPocController(BillOcrPocService pocService, BillBenchmarkService benchmarkService) {
        this.pocService = pocService;
        this.benchmarkService = benchmarkService;
    }

    @Operation(summary = "Check Gemini OCR configuration")
    @GetMapping("/gemini/health")
    public GeminiHealth geminiHealth() {
        return pocService.checkGeminiHealth();
    }

    @Operation(summary = "Run Phase 0 OCR extraction + deterministic math validation on a single bill image")
    @PostMapping(value = "/bill-ocr", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public OcrPocResult extractSingleBill(
            @RequestParam("file") MultipartFile file,
            @RequestParam(value = "model", required = false) String model
    ) {
        if (file == null || file.isEmpty()) {
            throw new OcrException(400, "Bill image file is required");
        }
        try {
            return pocService.extractBill(file.getBytes(), model);
        } catch (IOException e) {
            throw new OcrException(400, "Failed to read uploaded bill image", e);
        }
    }

    @Operation(summary = "Run Phase 0 batch benchmark on a local folder of bill images (optional *.expected.json ground truth)")
    @PostMapping("/benchmark")
    public BenchmarkReport runBenchmark(@Valid @RequestBody BenchmarkRequest request) {
        boolean includeDetails = Boolean.TRUE.equals(request.includeDetails());
        return benchmarkService.runFolderBenchmark(
                request.folderPath(),
                request.model(),
                includeDetails,
                request.reportOutputDir()
        );
    }
}
