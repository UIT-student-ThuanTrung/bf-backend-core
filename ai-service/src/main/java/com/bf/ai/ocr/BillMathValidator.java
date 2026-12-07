package com.bf.ai.ocr;

import com.bf.ai.ocr.OcrModels.IssueSeverity;
import com.bf.ai.ocr.OcrModels.MathIssue;
import com.bf.ai.ocr.OcrModels.RawBillExtraction;
import com.bf.ai.ocr.OcrModels.RawBillLine;
import com.bf.ai.ocr.OcrModels.ValidatedLine;
import com.bf.ai.ocr.OcrModels.ValidationSummary;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;

@Component
public class BillMathValidator {
    private static final int INVENTORY_ATTACHMENT_LIMIT_BYTES = 5 * 1024 * 1024;
    private static final BigDecimal LINE_ABS_TOLERANCE = new BigDecimal("5");
    private static final BigDecimal LINE_REL_TOLERANCE = new BigDecimal("0.01"); // 1%
    private static final BigDecimal TOTAL_ABS_TOLERANCE = new BigDecimal("10");

    private static final Map<String, String> UNIT_ALIASES = Map.ofEntries(
            Map.entry("kg", "kg"),
            Map.entry("kgs", "kg"),
            Map.entry("ky", "kg"),
            Map.entry("kilo", "kg"),
            Map.entry("kilogram", "kg"),
            Map.entry("g", "g"),
            Map.entry("gr", "g"),
            Map.entry("gam", "g"),
            Map.entry("gram", "g"),
            Map.entry("l", "lít"),
            Map.entry("lit", "lít"),
            Map.entry("liter", "lít"),
            Map.entry("litre", "lít"),
            Map.entry("ml", "ml"),
            Map.entry("thg", "thùng"),
            Map.entry("thung", "thùng"),
            Map.entry("ch", "chai"),
            Map.entry("chai", "chai"),
            Map.entry("hop", "hộp"),
            Map.entry("lon", "lon"),
            Map.entry("goi", "gói"),
            Map.entry("bich", "bịch"),
            Map.entry("bao", "bao"),
            Map.entry("cai", "cái"),
            Map.entry("cu", "củ"),
            Map.entry("qua", "quả"),
            Map.entry("trai", "trái"),
            Map.entry("bo", "bó"),
            Map.entry("vi", "vỉ"),
            Map.entry("loc", "lốc"),
            Map.entry("ket", "két"),
            Map.entry("can", "can"),
            Map.entry("hu", "hũ"),
            Map.entry("tui", "túi")
    );

    public ValidationSummary validate(RawBillExtraction extraction, int originalImageBytes) {
        var allIssues = new ArrayList<MathIssue>();
        var validatedLines = new ArrayList<ValidatedLine>();

        if (originalImageBytes > INVENTORY_ATTACHMENT_LIMIT_BYTES) {
            allIssues.add(new MathIssue(
                    "EXCEEDS_INVENTORY_UPLOAD_LIMIT",
                    IssueSeverity.WARNING,
                    null,
                    "Original image exceeds inventory-service 5 MiB upload limit; client compression is needed before upload"
            ));
        }

        if (extraction == null) {
            allIssues.add(new MathIssue("NULL_EXTRACTION", IssueSeverity.ERROR, null, "Model returned empty extraction"));
            return new ValidationSummary(List.of(), allIssues, BigDecimal.ZERO, null, false);
        }

        List<RawBillLine> rawLines = extraction.safeLines();
        if (rawLines.isEmpty()) {
            allIssues.add(new MathIssue("EMPTY_LINES", IssueSeverity.ERROR, null, "No line items extracted from bill"));
        }

        BigDecimal computedLinesTotal = BigDecimal.ZERO;
        for (int i = 0; i < rawLines.size(); i++) {
            RawBillLine raw = rawLines.get(i);
            var lineIssues = new ArrayList<MathIssue>();

            String rawName = raw.rawName() == null ? "" : raw.rawName().trim();
            if (rawName.isBlank()) {
                lineIssues.add(new MathIssue("MISSING_RAW_NAME", IssueSeverity.ERROR, i, "Line item name is missing"));
            }

            String rawUnit = raw.purchaseUnit() == null ? "" : raw.purchaseUnit().trim();
            String normalizedUnit = normalizeUnit(rawUnit);
            if (normalizedUnit.isBlank()) {
                lineIssues.add(new MathIssue("MISSING_UNIT", IssueSeverity.WARNING, i, "Purchase unit missing; user must select unit"));
            }

            BigDecimal qty = raw.quantity();
            BigDecimal unitPrice = raw.unitPrice();
            BigDecimal lineTotal = raw.lineTotal();
            boolean unitPriceInferred = false;
            boolean lineTotalInferred = false;

            if (qty == null || qty.signum() <= 0) {
                lineIssues.add(new MathIssue("INVALID_QUANTITY", IssueSeverity.ERROR, i, "Quantity must be positive"));
            }

            if (qty != null && qty.signum() > 0) {
                if (unitPrice == null && lineTotal != null && lineTotal.signum() >= 0) {
                    unitPrice = lineTotal.divide(qty, 2, RoundingMode.HALF_UP);
                    unitPriceInferred = true;
                    lineIssues.add(new MathIssue("INFERRED_UNIT_PRICE", IssueSeverity.INFO, i,
                            "Unit price was missing on bill and inferred from lineTotal / quantity"));
                } else if (lineTotal == null && unitPrice != null && unitPrice.signum() >= 0) {
                    lineTotal = qty.multiply(unitPrice).setScale(0, RoundingMode.HALF_UP);
                    lineTotalInferred = true;
                    lineIssues.add(new MathIssue("INFERRED_LINE_TOTAL", IssueSeverity.INFO, i,
                            "Line total was missing on bill and computed from quantity * unitPrice"));
                }
            }

            if (unitPrice != null && unitPrice.signum() < 0) {
                lineIssues.add(new MathIssue("NEGATIVE_UNIT_PRICE", IssueSeverity.ERROR, i, "Unit price cannot be negative"));
            } else if (unitPrice != null && unitPrice.signum() == 0) {
                lineIssues.add(new MathIssue("ZERO_PRICE_ITEM", IssueSeverity.WARNING, i,
                        "Zero-price line requires zeroPriceReason in inventory-service"));
            } else if (unitPrice == null) {
                lineIssues.add(new MathIssue("MISSING_UNIT_PRICE", IssueSeverity.ERROR, i, "Unit price could not be determined"));
            }

            if (qty != null && qty.signum() > 0 && unitPrice != null && unitPrice.signum() >= 0 && lineTotal != null) {
                BigDecimal expected = qty.multiply(unitPrice);
                BigDecimal diff = expected.subtract(lineTotal).abs();
                BigDecimal tolerance = LINE_ABS_TOLERANCE.max(lineTotal.abs().multiply(LINE_REL_TOLERANCE));
                if (diff.compareTo(tolerance) > 0) {
                    lineIssues.add(new MathIssue(
                            "LINE_MATH_MISMATCH",
                            IssueSeverity.WARNING,
                            i,
                            String.format("quantity (%s) * unitPrice (%s) = %s != lineTotal (%s)",
                                    qty.stripTrailingZeros().toPlainString(),
                                    unitPrice.stripTrailingZeros().toPlainString(),
                                    expected.setScale(2, RoundingMode.HALF_UP).stripTrailingZeros().toPlainString(),
                                    lineTotal.stripTrailingZeros().toPlainString())
                    ));
                }
            }

            if (lineTotal != null) {
                if (lineTotal.signum() < 0) {
                    lineIssues.add(new MathIssue("NEGATIVE_LINE_TOTAL", IssueSeverity.ERROR, i,
                            "Line total cannot be negative"));
                } else {
                    computedLinesTotal = computedLinesTotal.add(lineTotal);
                }
            }

            allIssues.addAll(lineIssues);
            validatedLines.add(new ValidatedLine(
                    i,
                    rawName,
                    rawUnit,
                    normalizedUnit,
                    qty,
                    unitPrice,
                    unitPriceInferred,
                    lineTotal,
                    lineTotalInferred,
                    raw.confidence(),
                    raw.note(),
                    List.copyOf(lineIssues)
            ));
        }

        BigDecimal discount = extraction.discount() == null ? BigDecimal.ZERO : extraction.discount().abs();
        BigDecimal vat = extraction.vatAmount() == null ? BigDecimal.ZERO : extraction.vatAmount();
        BigDecimal expectedInvoiceTotal = computedLinesTotal.subtract(discount).add(vat);

        if (extraction.totalAmount() != null) {
            BigDecimal rawDiff = computedLinesTotal.subtract(extraction.totalAmount()).abs();
            BigDecimal adjustedDiff = expectedInvoiceTotal.subtract(extraction.totalAmount()).abs();
            BigDecimal minDiff = rawDiff.min(adjustedDiff);
            BigDecimal tolerance = TOTAL_ABS_TOLERANCE.max(extraction.totalAmount().abs().multiply(LINE_REL_TOLERANCE));
            if (minDiff.compareTo(tolerance) > 0) {
                allIssues.add(new MathIssue(
                        "TOTAL_MISMATCH",
                        IssueSeverity.WARNING,
                        null,
                        String.format("Sum of lines (%s, adjusted %s) differs from invoice total (%s)",
                                computedLinesTotal.stripTrailingZeros().toPlainString(),
                                expectedInvoiceTotal.stripTrailingZeros().toPlainString(),
                                extraction.totalAmount().stripTrailingZeros().toPlainString())
                ));
            }
        }

        boolean mathValid = allIssues.stream().noneMatch(issue ->
                issue.severity() == IssueSeverity.ERROR
                        || "LINE_MATH_MISMATCH".equals(issue.code())
                        || "TOTAL_MISMATCH".equals(issue.code())
        );

        return new ValidationSummary(
                List.copyOf(validatedLines),
                List.copyOf(allIssues),
                computedLinesTotal,
                expectedInvoiceTotal,
                mathValid
        );
    }

    public static String normalizeUnit(String rawUnit) {
        if (rawUnit == null || rawUnit.isBlank()) {
            return "";
        }
        String trimmed = rawUnit.trim();
        String key = stripAccents(trimmed).toLowerCase(Locale.ROOT).replaceAll("[^a-z]", "");
        return UNIT_ALIASES.getOrDefault(key, trimmed.toLowerCase(Locale.ROOT));
    }

    public static String stripAccents(String input) {
        if (input == null) {
            return "";
        }
        String normalized = Normalizer.normalize(input, Normalizer.Form.NFD);
        return normalized.replaceAll("\\p{M}", "").replace('đ', 'd').replace('Đ', 'D');
    }
}
