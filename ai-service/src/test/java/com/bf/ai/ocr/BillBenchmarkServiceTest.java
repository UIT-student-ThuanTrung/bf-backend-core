package com.bf.ai.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.bf.ai.config.GeminiProperties;
import com.bf.ai.config.OcrImageProperties;
import com.bf.ai.ocr.OcrModels.ProviderRawResult;
import com.bf.ai.ocr.OcrModels.RawBillExtraction;
import com.bf.ai.ocr.OcrModels.RawBillLine;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class BillBenchmarkServiceTest {

    @TempDir
    Path tempDir;

    @Test
    void runsFolderBenchmarkComparesGroundTruthAndWritesReportFiles() throws IOException {
        Path samplesDir = tempDir.resolve("samples");
        Path reportsDir = tempDir.resolve("reports");
        Files.createDirectories(samplesDir);

        writePng(samplesDir.resolve("bill-01.png"));
        writePng(samplesDir.resolve("bill-02.png"));
        Files.writeString(samplesDir.resolve("bill-01.expected.json"), """
                {
                  "supplierName": "NCC A",
                  "totalAmount": 100000,
                  "lines": [
                    {"rawName": "Sữa tươi", "quantity": 2, "unitPrice": 50000, "lineTotal": 100000}
                  ]
                }
                """, StandardCharsets.UTF_8);

        var extraction = new RawBillExtraction(
                "NCC A", null, null, null, null, "VND",
                new BigDecimal("100000"), null, null, new BigDecimal("100000"),
                "CASH", null,
                List.of(new RawBillLine(
                        "Sữa tươi",
                        "lít",
                        new BigDecimal("2"),
                        new BigDecimal("50000"),
                        new BigDecimal("100000"),
                        new BigDecimal("0.97"),
                        null
                ))
        );
        var provider = mock(GeminiVisionBillOcrProvider.class);
        when(provider.extract(any(), eq("gemini-2.5-flash"))).thenReturn(new ProviderRawResult(
                "gemini-2.5-flash", GeminiVisionBillOcrProvider.PIPELINE_MODE, 250L, "{}", extraction
        ));
        var preprocessor = new ImagePreprocessor(new OcrImageProperties(1600, 0.85f));
        var pocService = new BillOcrPocService(preprocessor, provider, new BillMathValidator());
        var geminiProps = GeminiProperties.of(
                "https://generativelanguage.googleapis.com", "test-key", "gemini-2.5-flash", 0.0, 10, 60
        );
        var benchmarkService = new BillBenchmarkService(
                pocService, geminiProps, JsonMapper.builder().findAndAddModules().build()
        );

        var report = benchmarkService.runFolderBenchmark(samplesDir.toString(), null, false, reportsDir.toString());

        assertThat(report.model()).isEqualTo("gemini-2.5-flash");
        assertThat(report.totalFiles()).isEqualTo(2);
        assertThat(report.succeededFiles()).isEqualTo(2);
        assertThat(report.failedFiles()).isEqualTo(0);
        assertThat(report.mathValidFiles()).isEqualTo(2);
        assertThat(report.successRatePercent()).isEqualTo(100.0);
        assertThat(report.mathValidRatePercent()).isEqualTo(100.0);
        assertThat(report.groundTruthFiles()).isEqualTo(1);
        assertThat(report.totalAmountAccuracyPercent()).isEqualTo(100.0);
        assertThat(report.lineCountAccuracyPercent()).isEqualTo(100.0);
        assertThat(report.p50LatencyMs()).isEqualTo(250L);

        try (var files = Files.list(reportsDir)) {
            var names = files.map(p -> p.getFileName().toString()).toList();
            assertThat(names).anyMatch(n -> n.endsWith(".json"));
            assertThat(names).anyMatch(n -> n.endsWith(".md"));
        }
    }

    private static void writePng(Path path) throws IOException {
        var img = new BufferedImage(320, 240, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, 320, 240);
        g.dispose();
        ImageIO.write(img, "png", path.toFile());
    }
}
