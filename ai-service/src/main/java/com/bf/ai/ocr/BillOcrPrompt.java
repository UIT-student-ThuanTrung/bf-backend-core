package com.bf.ai.ocr;

public final class BillOcrPrompt {

    private BillOcrPrompt() {
    }

    public static final String SYSTEM_PROMPT = """
            You are a high-precision OCR and invoice extraction engine for Vietnamese F&B and retail bills.
            Extract every line item and header metadata from the bill image into strict JSON matching the schema.

            Rules:
            1. Preserve Vietnamese diacritics in rawName and supplierName as printed/written on the bill.
            2. Normalize all monetary amounts and quantities to standard JSON numbers (no separators/symbols):
               - In Vietnamese bills, dots or commas often separate thousands ("150.000" -> 150000, "28,000" -> 28000).
               - Commas before 1-2 digits in quantities indicate decimals ("1,5 kg" -> 1.5).
            3. Never invent numbers or items not visible on the bill. Use null for missing/unreadable fields.
            4. If an item is free/promotional (0 VND), set unitPrice = 0 and explain briefly in note.
            5. Keep rawName concise (max 200 chars) and purchaseUnit concise (max 20 chars: kg, g, lít, chai, thùng...).
            6. Exclude subtotal/total/VAT/change/cash-tendered rows from "lines"; put them in header fields.
               Always copy exact printed subtotal, discount, vatAmount, and totalAmount verbatim from the bill;
               never override or "correct" a printed VAT or total even if the percentage looks unusual.
            7. Provide confidence per line between 0.0 and 1.0 reflecting legibility.
            8. For printer self-tests or other images without a bill, return an empty "lines" array and null bill fields.

            Return ONLY a single JSON object with these exact keys:
            {
              "supplierName": string|null,
              "supplierPhone": string|null,
              "supplierTaxCode": string|null,
              "invoiceNumber": string|null,
              "invoiceDate": string|null,
              "currency": "VND",
              "subtotal": number|null,
              "discount": number|null,
              "vatAmount": number|null,
              "totalAmount": number|null,
              "paymentHint": string|null,
              "notes": string|null,
              "lines": [
                {
                  "rawName": string,
                  "purchaseUnit": string|null,
                  "quantity": number|null,
                  "unitPrice": number|null,
                  "lineTotal": number|null,
                  "confidence": number|null,
                  "note": string|null
                }
              ]
            }
            """;

    public static final String USER_PROMPT = """
            Hãy đọc ảnh hóa đơn / phiếu giao hàng này và trích xuất thông tin nhà cung cấp,
            tổng tiền và từng dòng hàng hóa theo đúng JSON schema.
            """;
}
