package com.bf.ai.ocr;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.ai.ocr.OcrModels.RawBillExtraction;
import com.bf.ai.ocr.OcrModels.RawBillLine;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;

class BillMathValidatorTest {

    private final BillMathValidator validator = new BillMathValidator();

    @Test
    void validatesExactMathAndNormalizesVietnameseUnits() {
        var extraction = new RawBillExtraction(
                "NCC Thực Phẩm Sạch",
                "0909123456",
                "0312345678",
                "HD-001",
                "2026-11-24",
                "VND",
                new BigDecimal("350000"),
                new BigDecimal("10000"),
                new BigDecimal("34000"),
                new BigDecimal("374000"),
                "BANK",
                null,
                List.of(
                        new RawBillLine(
                                "Sữa tươi VNM",
                                "Thg",
                                new BigDecimal("2"),
                                new BigDecimal("150000"),
                                new BigDecimal("300000"),
                                new BigDecimal("0.98"),
                                null
                        ),
                        new RawBillLine(
                                "Đường cát",
                                "Ký",
                                new BigDecimal("2"),
                                new BigDecimal("25000"),
                                new BigDecimal("50000"),
                                new BigDecimal("0.95"),
                                null
                        )
                )
        );

        var summary = validator.validate(extraction, 120_000);

        assertThat(summary.mathValid()).isTrue();
        assertThat(summary.issues()).isEmpty();
        assertThat(summary.lines().get(0).normalizedUnit()).isEqualTo("thùng");
        assertThat(summary.lines().get(1).normalizedUnit()).isEqualTo("kg");
        assertThat(summary.computedLinesTotal()).isEqualByComparingTo("350000");
        assertThat(summary.expectedInvoiceTotal()).isEqualByComparingTo("374000");
    }

    @Test
    void infersMissingUnitPriceAndFlagsZeroPriceItem() {
        var extraction = new RawBillExtraction(
                "Đại lý A",
                null,
                null,
                null,
                null,
                "VND",
                null,
                null,
                null,
                new BigDecimal("100000"),
                null,
                null,
                List.of(
                        new RawBillLine(
                                "Cà phê hạt",
                                "kg",
                                new BigDecimal("2"),
                                null,
                                new BigDecimal("100000"),
                                new BigDecimal("0.90"),
                                null
                        ),
                        new RawBillLine(
                                "Ly mẫu tặng",
                                "cái",
                                new BigDecimal("10"),
                                BigDecimal.ZERO,
                                BigDecimal.ZERO,
                                new BigDecimal("0.90"),
                                "Hàng tặng"
                        )
                )
        );

        var summary = validator.validate(extraction, 50_000);

        assertThat(summary.mathValid()).isTrue();
        assertThat(summary.lines().get(0).unitPriceInferred()).isTrue();
        assertThat(summary.lines().get(0).unitPrice()).isEqualByComparingTo("50000");
        assertThat(summary.issues()).extracting("code")
                .contains("INFERRED_UNIT_PRICE", "ZERO_PRICE_ITEM");
    }

    @Test
    void rejectsNegativeLineTotalEvenWithinRoundingTolerance() {
        var line = new RawBillLine("Ingredient", "kg", BigDecimal.ONE, BigDecimal.ONE,
                BigDecimal.ONE.negate(), null, null);
        var extraction = new RawBillExtraction(null, null, null, null, null, "VND",
                null, null, null, BigDecimal.ZERO, null, null, List.of(line));

        var result = validator.validate(extraction, 128);

        assertThat(result.mathValid()).isFalse();
        assertThat(result.issues()).extracting("code").containsExactly("NEGATIVE_LINE_TOTAL");
    }

    @Test
    void detectsLineMathMismatchTotalMismatchAndOversizedOriginalImage() {
        var extraction = new RawBillExtraction(
                "Chợ đầu mối",
                null,
                null,
                null,
                null,
                "VND",
                null,
                null,
                null,
                new BigDecimal("500000"),
                null,
                null,
                List.of(
                        new RawBillLine(
                                "Thịt bò",
                                "kg",
                                new BigDecimal("2"),
                                new BigDecimal("200000"),
                                new BigDecimal("350000"),
                                new BigDecimal("0.75"),
                                null
                        )
                )
        );

        var summary = validator.validate(extraction, 6 * 1024 * 1024);

        assertThat(summary.mathValid()).isFalse();
        assertThat(summary.issues()).extracting("code")
                .contains("LINE_MATH_MISMATCH", "TOTAL_MISMATCH", "EXCEEDS_INVENTORY_UPLOAD_LIMIT");
    }
}
