package com.bf.ai.mapper;

import com.bf.ai.dto.response.BillOcrIssueResponse;
import com.bf.ai.dto.response.BillOcrLineResponse;
import com.bf.ai.dto.response.BillOcrResponse;
import com.bf.ai.ocr.OcrModels.OcrPocResult;
import com.bf.ai.ocr.OcrModels.RawBillLine;
import com.bf.ai.ocr.OcrModels.ValidatedLine;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class BillOcrMapper {

    public BillOcrResponse toResponse(OcrPocResult result) {
        var extraction = result.extraction();
        var validation = result.validation();
        var issues = new ArrayList<BillOcrIssueResponse>();
        validation.issues().forEach(issue -> issues.add(new BillOcrIssueResponse(
                issue.code(), issue.severity().name(), null, issue.lineIndex(), issue.message())));
        addMissingField(issues, "supplierName", extraction.supplierName());
        addMissingField(issues, "invoiceNumber", extraction.invoiceNumber());
        addMissingField(issues, "invoiceDate", extraction.invoiceDate());
        addMissingField(issues, "totalAmount", extraction.totalAmount());

        List<BillOcrLineResponse> lines = validation.lines().stream()
                .map(line -> toLine(extraction.safeLines().get(line.lineIndex()), line))
                .toList();

        return new BillOcrResponse(
                result.model(),
                extraction.supplierName(),
                extraction.supplierPhone(),
                extraction.supplierTaxCode(),
                extraction.invoiceNumber(),
                extraction.invoiceDate(),
                extraction.currency(),
                extraction.subtotal(),
                extraction.discount(),
                extraction.vatAmount(),
                extraction.totalAmount(),
                extraction.paymentHint(),
                extraction.notes(),
                lines,
                validation.computedLinesTotal(),
                validation.expectedInvoiceTotal(),
                validation.mathValid(),
                List.copyOf(issues));
    }

    private static BillOcrLineResponse toLine(RawBillLine raw, ValidatedLine validated) {
        return new BillOcrLineResponse(
                raw.rawName(),
                raw.purchaseUnit(),
                validated.normalizedUnit().isEmpty() ? null : validated.normalizedUnit(),
                raw.quantity(),
                raw.unitPrice(),
                raw.lineTotal(),
                validated.unitPriceInferred() ? validated.unitPrice() : null,
                validated.lineTotalInferred() ? validated.lineTotal() : null,
                raw.confidence(),
                raw.note());
    }

    private static void addMissingField(List<BillOcrIssueResponse> issues, String field, Object value) {
        if (value == null || value instanceof String text && text.isBlank()) {
            issues.add(new BillOcrIssueResponse(
                    "MISSING_FIELD", "WARNING", field, null, "Field is missing or unreadable"));
        }
    }
}
