package com.bf.ai.ocr;

import com.bf.ai.config.GeminiProperties;
import com.bf.ai.ocr.OcrModels.BenchmarkCaseResult;
import com.bf.ai.ocr.OcrModels.BenchmarkReport;
import com.bf.ai.ocr.OcrModels.ExpectedBillGroundTruth;
import com.bf.ai.ocr.OcrModels.ExpectedBillLine;
import com.bf.ai.ocr.OcrModels.GroundTruthComparison;
import com.bf.ai.ocr.OcrModels.IssueSeverity;
import com.bf.ai.ocr.OcrModels.OcrPocResult;
import com.bf.ai.ocr.OcrModels.ValidatedLine;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import tools.jackson.databind.json.JsonMapper;

@Service
public class BillBenchmarkService {
    private static final BigDecimal TOTAL_MATCH_TOLERANCE = new BigDecimal("10");
    private static final BigDecimal QTY_MATCH_TOLERANCE = new BigDecimal("0.001");
    private static final DateTimeFormatter FILE_TS = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    private final BillOcrPocService pocService;
    private final GeminiProperties geminiProperties;
    private final JsonMapper jsonMapper;

    public BillBenchmarkService(
            BillOcrPocService pocService,
            GeminiProperties geminiProperties,
            JsonMapper jsonMapper
    ) {
        this.pocService = pocService;
        this.geminiProperties = geminiProperties;
        this.jsonMapper = jsonMapper;
    }

    public BenchmarkReport runFolderBenchmark(
            String folderPath,
            String modelOverride,
            boolean includeDetails,
            String reportOutputDir
    ) {
        if (folderPath == null || folderPath.isBlank()) {
            throw new OcrException(400, "folderPath is required");
        }
        Path dir = Path.of(folderPath).toAbsolutePath().normalize();
        if (!Files.exists(dir) || !Files.isDirectory(dir)) {
            throw new OcrException(400, "Benchmark folder does not exist or is not a directory: " + dir);
        }

        List<Path> imageFiles;
        try (Stream<Path> stream = Files.list(dir)) {
            imageFiles = stream
                    .filter(Files::isRegularFile)
                    .filter(BillBenchmarkService::isSupportedImage)
                    .sorted(Comparator.comparing(p -> p.getFileName().toString().toLowerCase(Locale.ROOT)))
                    .toList();
        } catch (IOException e) {
            throw new OcrException(500, "Failed to list benchmark directory: " + dir, e);
        }

        if (imageFiles.isEmpty()) {
            throw new OcrException(400, "No PNG/JPEG images found in folder: " + dir);
        }

        String effectiveModel = (modelOverride == null || modelOverride.isBlank())
                ? geminiProperties.model()
                : modelOverride.trim();

        var cases = new ArrayList<BenchmarkCaseResult>();
        var latencies = new ArrayList<Long>();
        int succeeded = 0;
        int mathValidCount = 0;
        int gtFiles = 0;
        int gtTotalMatches = 0;
        int gtLineCountMatches = 0;

        for (Path imagePath : imageFiles) {
            String fileName = imagePath.getFileName().toString();
            ExpectedBillGroundTruth expected = loadGroundTruthIfPresent(imagePath);
            if (expected != null) {
                gtFiles++;
            }

            try {
                byte[] bytes = Files.readAllBytes(imagePath);
                OcrPocResult result = pocService.extractBill(bytes, effectiveModel);
                succeeded++;
                latencies.add(result.latencyMs());
                if (result.validation().mathValid()) {
                    mathValidCount++;
                }

                int warningCount = (int) result.validation().issues().stream()
                        .filter(i -> i.severity() == IssueSeverity.WARNING)
                        .count();
                int errorCount = (int) result.validation().issues().stream()
                        .filter(i -> i.severity() == IssueSeverity.ERROR)
                        .count();

                GroundTruthComparison comparison = expected == null ? null : compare(expected, result);
                if (comparison != null) {
                    if (comparison.totalMatched()) {
                        gtTotalMatches++;
                    }
                    if (comparison.lineCountMatched()) {
                        gtLineCountMatches++;
                    }
                }

                cases.add(new BenchmarkCaseResult(
                        fileName,
                        true,
                        null,
                        result.latencyMs(),
                        result.validation().lines().size(),
                        result.validation().mathValid(),
                        warningCount,
                        errorCount,
                        result.extraction() == null ? null : result.extraction().totalAmount(),
                        comparison,
                        includeDetails ? result : null
                ));
            } catch (Exception e) {
                cases.add(new BenchmarkCaseResult(
                        fileName,
                        false,
                        e.getMessage(),
                        0L,
                        0,
                        false,
                        0,
                        1,
                        null,
                        null,
                        null
                ));
            }
        }

        int total = imageFiles.size();
        int failed = total - succeeded;
        latencies.sort(Long::compareTo);

        long avgLatency = latencies.isEmpty() ? 0L : Math.round(latencies.stream().mapToLong(Long::longValue).average().orElse(0));
        long p50 = percentile(latencies, 50);
        long p95 = percentile(latencies, 95);
        long max = latencies.isEmpty() ? 0L : latencies.getLast();

        BenchmarkReport report = new BenchmarkReport(
                Instant.now(),
                dir.toString(),
                effectiveModel,
                total,
                succeeded,
                failed,
                mathValidCount,
                percent(succeeded, total),
                percent(mathValidCount, total),
                avgLatency,
                p50,
                p95,
                max,
                gtFiles == 0 ? null : gtFiles,
                gtFiles == 0 ? null : percent(gtTotalMatches, gtFiles),
                gtFiles == 0 ? null : percent(gtLineCountMatches, gtFiles),
                List.copyOf(cases)
        );

        if (reportOutputDir != null && !reportOutputDir.isBlank()) {
            writeReportFiles(Path.of(reportOutputDir).toAbsolutePath().normalize(), report);
        }
        return report;
    }

    private ExpectedBillGroundTruth loadGroundTruthIfPresent(Path imagePath) {
        String name = imagePath.getFileName().toString();
        int dot = name.lastIndexOf('.');
        String baseName = dot > 0 ? name.substring(0, dot) : name;
        Path expectedPath = imagePath.getParent().resolve(baseName + ".expected.json");
        if (!Files.exists(expectedPath)) {
            return null;
        }
        try {
            return jsonMapper.readValue(Files.readString(expectedPath, StandardCharsets.UTF_8), ExpectedBillGroundTruth.class);
        } catch (IOException e) {
            throw new OcrException(400, "Invalid ground truth JSON file: " + expectedPath, e);
        }
    }

    private GroundTruthComparison compare(ExpectedBillGroundTruth expected, OcrPocResult actual) {
        BigDecimal extractedTotal = actual.extraction() == null ? null : actual.extraction().totalAmount();
        boolean totalMatched = expected.totalAmount() != null
                && extractedTotal != null
                && expected.totalAmount().subtract(extractedTotal).abs().compareTo(TOTAL_MATCH_TOLERANCE) <= 0;

        List<ExpectedBillLine> expLines = expected.lines() == null ? List.of() : expected.lines();
        List<ValidatedLine> actLines = actual.validation().lines();
        boolean lineCountMatched = expLines.size() == actLines.size();

        int matchedQty = 0;
        int matchedLineTotal = 0;
        int paired = Math.min(expLines.size(), actLines.size());
        for (int i = 0; i < paired; i++) {
            ExpectedBillLine exp = expLines.get(i);
            ValidatedLine act = actLines.get(i);
            if (exp.quantity() != null && act.quantity() != null
                    && exp.quantity().subtract(act.quantity()).abs().compareTo(QTY_MATCH_TOLERANCE) <= 0) {
                matchedQty++;
            }
            if (exp.lineTotal() != null && act.lineTotal() != null
                    && exp.lineTotal().subtract(act.lineTotal()).abs().compareTo(TOTAL_MATCH_TOLERANCE) <= 0) {
                matchedLineTotal++;
            }
        }

        return new GroundTruthComparison(
                totalMatched,
                lineCountMatched,
                expLines.size(),
                actLines.size(),
                matchedQty,
                matchedLineTotal
        );
    }

    private void writeReportFiles(Path outDir, BenchmarkReport report) {
        try {
            Files.createDirectories(outDir);
            String safeModel = report.model().replaceAll("[^a-zA-Z0-9._-]", "_");
            String prefix = "ocr-benchmark-" + safeModel + "-" + FILE_TS.format(report.generatedAt());
            Files.writeString(
                    outDir.resolve(prefix + ".json"),
                    jsonMapper.writerWithDefaultPrettyPrinter().writeValueAsString(report),
                    StandardCharsets.UTF_8
            );
            Files.writeString(
                    outDir.resolve(prefix + ".md"),
                    renderMarkdown(report),
                    StandardCharsets.UTF_8
            );
        } catch (IOException e) {
            throw new OcrException(500, "Failed to save benchmark report to " + outDir, e);
        }
    }

    private String renderMarkdown(BenchmarkReport r) {
        var sb = new StringBuilder();
        sb.append("# Phase 0 Bill OCR Benchmark Report\n\n");
        sb.append("- **Generated At (UTC):** ").append(r.generatedAt()).append('\n');
        sb.append("- **Model:** `").append(r.model()).append("`\n");
        sb.append("- **Folder:** `").append(r.folderPath()).append("`\n");
        sb.append("- **Files:** ").append(r.succeededFiles()).append('/').append(r.totalFiles())
                .append(" succeeded (").append(r.successRatePercent()).append("%)\n");
        sb.append("- **Math Valid:** ").append(r.mathValidFiles()).append('/').append(r.totalFiles())
                .append(" (").append(r.mathValidRatePercent()).append("%)\n");
        sb.append("- **Latency (ms):** avg=").append(r.avgLatencyMs())
                .append(", p50=").append(r.p50LatencyMs())
                .append(", p95=").append(r.p95LatencyMs())
                .append(", max=").append(r.maxLatencyMs()).append('\n');
        if (r.groundTruthFiles() != null) {
            sb.append("- **Ground Truth Files:** ").append(r.groundTruthFiles())
                    .append(" | Total Accuracy: ").append(r.totalAmountAccuracyPercent()).append('%')
                    .append(" | Line Count Accuracy: ").append(r.lineCountAccuracyPercent()).append("%\n");
        }
        sb.append("\n| File | Status | Latency (ms) | Lines | Math Valid | Warnings | Extracted Total | Error |\n");
        sb.append("|---|---|---:|---:|---|---:|---:|---|\n");
        for (BenchmarkCaseResult c : r.cases()) {
            sb.append("| ").append(c.fileName())
                    .append(" | ").append(c.success() ? "OK" : "FAIL")
                    .append(" | ").append(c.latencyMs())
                    .append(" | ").append(c.extractedLineCount())
                    .append(" | ").append(c.mathValid() ? "YES" : "NO")
                    .append(" | ").append(c.warningCount())
                    .append(" | ").append(c.extractedTotal() == null ? "-" : c.extractedTotal().toPlainString())
                    .append(" | ").append(c.error() == null ? "" : c.error().replace('|', '/'))
                    .append(" |\n");
        }
        return sb.toString();
    }

    private static boolean isSupportedImage(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".jpg") || name.endsWith(".jpeg") || name.endsWith(".png");
    }

    private static long percentile(List<Long> sorted, int p) {
        if (sorted.isEmpty()) {
            return 0L;
        }
        int idx = (int) Math.ceil((p / 100.0) * sorted.size()) - 1;
        return sorted.get(Math.max(0, Math.min(idx, sorted.size() - 1)));
    }

    private static double percent(int part, int total) {
        if (total == 0) {
            return 0.0;
        }
        return Math.round((part * 10000.0) / total) / 100.0;
    }
}
