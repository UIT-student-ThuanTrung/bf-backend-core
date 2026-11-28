package com.bf.kitchen.print.formatter;

import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.enums.PrinterProtocol;
import org.springframework.stereotype.Component;

import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.NumberFormat;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;

/**
 * Engine sinh lệnh in chuẩn hóa cho máy in nhiệt 58mm/80mm, máy in tem ly (TSPL/ESC-POS)
 * và bản HTML fallback cho trình duyệt Chrome/Safari trên PC, Tablet Android, iPad (US-31, NFR-09).
 */
@Component
public class ThermalPrintFormatter {

    public static final byte[] ESC_INIT = new byte[]{0x1B, 0x40}; // ESC @
    public static final byte[] ESC_CUT = new byte[]{0x1D, 0x56, 0x41, 0x00}; // GS V A 0
    public static final byte[] ESC_CASH_DRAWER_KICK = new byte[]{0x1B, 0x70, 0x00, 0x19, (byte) 0xFA}; // ESC p 0 25 250

    private static final DateTimeFormatter VN_TIME_FMT = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm:ss")
            .withZone(ZoneId.of("Asia/Ho_Chi_Minh"));

    public record RenderedPrintPayload(
            String plainText,
            String htmlContent,
            String rawCommandBase64,
            int labelCount
    ) {}

    public RenderedPrintPayload render(PrintRenderModel model, PaperWidth paperWidth, PrinterProtocol protocol) {
        PaperWidth effectiveWidth = paperWidth != null ? paperWidth : PaperWidth.MM_80;
        PrinterProtocol effectiveProtocol = protocol != null ? protocol : PrinterProtocol.ESC_POS;
        PrintDocumentType docType = model.getDocumentType() != null ? model.getDocumentType() : PrintDocumentType.KITCHEN_TICKET;

        return switch (docType) {
            case CUP_LABEL -> renderCupLabels(model, effectiveWidth, effectiveProtocol);
            case CASH_DRAWER -> renderCashDrawerOnly();
            case TEST_PAGE -> renderTestPage(model, effectiveWidth);
            case KITCHEN_TICKET -> renderKitchenTicket(model, effectiveWidth);
            case PRE_BILL, RECEIPT -> renderBillOrReceipt(model, effectiveWidth);
        };
    }

    private RenderedPrintPayload renderKitchenTicket(PrintRenderModel model, PaperWidth paperWidth) {
        int cols = paperWidth.getLineChars();
        String sep = "=".repeat(cols);
        String dash = "-".repeat(cols);
        Instant printedAt = model.getPrintedAt() != null ? model.getPrintedAt() : Instant.now();

        StringBuilder sb = new StringBuilder();
        sb.append(sep).append("\n");
        sb.append(center("PHIEU CHE BIEN", cols)).append("\n");
        if (model.getPrepAreaName() != null && !model.getPrepAreaName().isBlank()) {
            sb.append(center(model.getPrepAreaName().toUpperCase(Locale.ROOT), cols)).append("\n");
        }
        if (model.isReprint()) {
            sb.append(center(reprintBanner(model.getCopyNumber()), cols)).append("\n");
        }
        sb.append(sep).append("\n");
        appendWrapped(sb, "Don: " + safe(model.getOrderCode(), safe(model.getTicketNumber(), "N/A")), cols);
        if (model.getTableName() != null && !model.getTableName().isBlank()) {
            appendWrapped(sb, "Ban: " + model.getTableName(), cols);
        }
        if (model.getQueueNo() != null && !model.getQueueNo().isBlank()) {
            appendWrapped(sb, "So goi do: #" + model.getQueueNo(), cols);
        }
        appendWrapped(sb, "Loai: " + safe(model.getOrderType(), "DINE_IN"), cols);
        appendWrapped(sb, "Gio: " + VN_TIME_FMT.format(printedAt), cols);
        sb.append(dash).append("\n");

        if (model.getItems() != null) {
            for (var item : model.getItems()) {
                String title = item.getQuantity() + "x " + safe(item.getProductName(), "Mon");
                if (item.getVariantName() != null && !item.getVariantName().isBlank()) {
                    title += " (" + item.getVariantName() + ")";
                }
                appendWrapped(sb, title, cols);
                if (item.getOptionsSummary() != null && !item.getOptionsSummary().isBlank()) {
                    appendWrapped(sb, "  + " + item.getOptionsSummary(), cols);
                }
                if (item.getNote() != null && !item.getNote().isBlank()) {
                    appendWrapped(sb, "  * Ghi chu: " + item.getNote(), cols);
                }
            }
        }
        sb.append(sep).append("\n\n\n");

        String plain = sb.toString();
        byte[] raw = wrapEscPos(plain, false);
        String html = buildSimpleHtml(plain, paperWidth.getWidthMm(), "Phiếu chế biến");
        return new RenderedPrintPayload(plain, html, Base64.getEncoder().encodeToString(raw), 1);
    }

    /**
     * US-31: Tem ly in theo từng ly (mỗi đơn vị số lượng tách thành 1 tem riêng 1/N, 2/N...).
     */
    private RenderedPrintPayload renderCupLabels(PrintRenderModel model, PaperWidth paperWidth, PrinterProtocol protocol) {
        record SingleCup(String productName, String variantName, String optionsSummary, String note) {}

        List<SingleCup> cups = new ArrayList<>();
        if (model.getItems() != null) {
            for (var item : model.getItems()) {
                int qty = Math.max(1, item.getQuantity());
                for (int i = 0; i < qty; i++) {
                    cups.add(new SingleCup(
                            safe(item.getProductName(), "Do uong"),
                            item.getVariantName(),
                            item.getOptionsSummary(),
                            item.getNote()
                    ));
                }
            }
        }
        int totalCups = cups.size();
        Instant printedAt = model.getPrintedAt() != null ? model.getPrintedAt() : Instant.now();
        String timeStr = VN_TIME_FMT.format(printedAt);
        String headerRef = model.getQueueNo() != null && !model.getQueueNo().isBlank()
                ? "#" + model.getQueueNo()
                : (model.getTableName() != null && !model.getTableName().isBlank()
                ? model.getTableName()
                : safe(model.getOrderCode(), "ORDER"));

        int cols = Math.max(20, paperWidth.getLineChars());
        StringBuilder plainBuilder = new StringBuilder();
        StringBuilder htmlBuilder = new StringBuilder();
        htmlBuilder.append("<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><style>")
                .append("@page { size: ").append(paperWidth.getWidthMm()).append("mm 30mm; margin: 1mm; }")
                .append("body { font-family: monospace; font-size: 11px; margin: 0; }")
                .append(".cup-label { page-break-after: always; border: 1px dashed #999; padding: 4px; margin-bottom: 4px; }")
                .append("</style></head><body>");

        ByteArrayOutputStream rawStream = new ByteArrayOutputStream();
        int widthMm = paperWidth == PaperWidth.LABEL_50X30 ? 50 : 40;

        for (int idx = 0; idx < totalCups; idx++) {
            SingleCup cup = cups.get(idx);
            String cupIndex = (idx + 1) + "/" + totalCups;
            String title = cup.productName()
                    + (cup.variantName() != null && !cup.variantName().isBlank() ? " (" + cup.variantName() + ")" : "");

            StringBuilder oneLabel = new StringBuilder();
            oneLabel.append("-".repeat(cols)).append("\n");
            oneLabel.append(leftRight(headerRef, "Ly " + cupIndex, cols)).append("\n");
            if (model.isReprint()) {
                oneLabel.append(center(reprintBanner(model.getCopyNumber()), cols)).append("\n");
            }
            appendWrapped(oneLabel, title, cols);
            if (cup.optionsSummary() != null && !cup.optionsSummary().isBlank()) {
                for (String opt : cup.optionsSummary().split("[,;]\\s*")) {
                    if (!opt.isBlank()) {
                        appendWrapped(oneLabel, "+ " + opt.trim(), cols);
                    }
                }
            }
            if (cup.note() != null && !cup.note().isBlank()) {
                appendWrapped(oneLabel, "* " + cup.note(), cols);
            }
            oneLabel.append(timeStr).append("\n");
            oneLabel.append("-".repeat(cols)).append("\n");

            plainBuilder.append(oneLabel);

            htmlBuilder.append("<div class=\"cup-label\"><pre>")
                    .append(escapeHtml(oneLabel.toString()))
                    .append("</pre></div>");

            if (protocol == PrinterProtocol.TSPL) {
                String tspl = buildTsplCupLabel(widthMm, 30, headerRef, cupIndex, title,
                        cup.optionsSummary(), cup.note(), timeStr, model.isReprint(), model.getCopyNumber());
                rawStream.writeBytes(tspl.getBytes(StandardCharsets.UTF_8));
            } else {
                rawStream.writeBytes(wrapEscPos(oneLabel.toString() + "\n", false));
            }
        }

        htmlBuilder.append("</body></html>");
        return new RenderedPrintPayload(
                plainBuilder.toString(),
                htmlBuilder.toString(),
                Base64.getEncoder().encodeToString(rawStream.toByteArray()),
                totalCups
        );
    }

    private RenderedPrintPayload renderBillOrReceipt(PrintRenderModel model, PaperWidth paperWidth) {
        int cols = paperWidth.getLineChars();
        String sep = "=".repeat(cols);
        String dash = "-".repeat(cols);
        Instant printedAt = model.getPrintedAt() != null ? model.getPrintedAt() : Instant.now();
        NumberFormat nf = NumberFormat.getInstance(Locale.US);
        boolean isPreBill = model.getDocumentType() == PrintDocumentType.PRE_BILL;

        StringBuilder sb = new StringBuilder();
        sb.append(sep).append("\n");
        sb.append(center(safe(model.getStoreName(), "NHA HANG FN&B").toUpperCase(Locale.ROOT), cols)).append("\n");
        if (model.getStoreAddress() != null && !model.getStoreAddress().isBlank()) {
            sb.append(center(model.getStoreAddress(), cols)).append("\n");
        }
        if (model.getStorePhone() != null && !model.getStorePhone().isBlank()) {
            sb.append(center("DT: " + model.getStorePhone(), cols)).append("\n");
        }
        sb.append(center(isPreBill ? "PHIEU TAM TINH" : "HOA DON THANH TOAN", cols)).append("\n");
        if (isPreBill) {
            sb.append(center("(CHUA THANH TOAN)", cols)).append("\n");
        }
        if (model.isReprint()) {
            sb.append(center(reprintBanner(model.getCopyNumber()), cols)).append("\n");
        }
        sb.append(sep).append("\n");
        appendWrapped(sb, "Ma don: " + safe(model.getOrderCode(), "N/A"), cols);
        if (model.getTableName() != null && !model.getTableName().isBlank()) {
            appendWrapped(sb, "Ban: " + model.getTableName(), cols);
        }
        if (model.getQueueNo() != null && !model.getQueueNo().isBlank()) {
            appendWrapped(sb, "So thu tu: " + model.getQueueNo(), cols);
        }
        if (model.getCashierName() != null && !model.getCashierName().isBlank()) {
            appendWrapped(sb, "Thu ngan: " + model.getCashierName(), cols);
        }
        appendWrapped(sb, "Gio: " + VN_TIME_FMT.format(printedAt), cols);
        sb.append(dash).append("\n");

        if (model.getItems() != null) {
            for (var item : model.getItems()) {
                String name = safe(item.getProductName(), "Mon");
                if (item.getVariantName() != null && !item.getVariantName().isBlank()) {
                    name += " (" + item.getVariantName() + ")";
                }
                appendWrapped(sb, name, cols);
                String qtyPrice = "  " + item.getQuantity() + " x " + formatMoney(nf, item.getUnitPrice());
                String lineTotal = formatMoney(nf, item.getLineTotal());
                sb.append(leftRight(qtyPrice, lineTotal, cols)).append("\n");
                if (item.getOptionsSummary() != null && !item.getOptionsSummary().isBlank()) {
                    appendWrapped(sb, "  + " + item.getOptionsSummary(), cols);
                }
                if (item.getNote() != null && !item.getNote().isBlank()) {
                    appendWrapped(sb, "  * " + item.getNote(), cols);
                }
            }
        }

        sb.append(dash).append("\n");
        if (model.getNetAmount() != null) {
            sb.append(leftRight("Tien hang (Net):", formatMoney(nf, model.getNetAmount()), cols)).append("\n");
        }
        if (model.getDiscountAmount() != null && model.getDiscountAmount().compareTo(BigDecimal.ZERO) > 0) {
            sb.append(leftRight("Giam gia:", "-" + formatMoney(nf, model.getDiscountAmount()), cols)).append("\n");
        }
        if (model.getServiceFeeAmount() != null && model.getServiceFeeAmount().compareTo(BigDecimal.ZERO) > 0) {
            sb.append(leftRight("Phi dich vu:", formatMoney(nf, model.getServiceFeeAmount()), cols)).append("\n");
        }
        if (model.getVatAmount() != null) {
            sb.append(leftRight("Thue VAT:", formatMoney(nf, model.getVatAmount()), cols)).append("\n");
        }
        sb.append(sep).append("\n");
        sb.append(leftRight("TONG THANH TOAN:", formatMoney(nf, model.getTotalPayable()), cols)).append("\n");
        sb.append(sep).append("\n");

        if (!isPreBill && model.getPayments() != null && !model.getPayments().isEmpty()) {
            for (var p : model.getPayments()) {
                sb.append(leftRight("TT " + safe(p.getPaymentMethod(), "OTHER") + ":", formatMoney(nf, p.getAmount()), cols)).append("\n");
            }
            if (model.getCashReceived() != null) {
                sb.append(leftRight("Khach dua:", formatMoney(nf, model.getCashReceived()), cols)).append("\n");
            }
            if (model.getChangeDue() != null && model.getChangeDue().compareTo(BigDecimal.ZERO) > 0) {
                sb.append(leftRight("Tien thoi:", formatMoney(nf, model.getChangeDue()), cols)).append("\n");
            }
            if (model.getBalanceDue() != null && model.getBalanceDue().compareTo(BigDecimal.ZERO) > 0) {
                sb.append(leftRight("Con lai:", formatMoney(nf, model.getBalanceDue()), cols)).append("\n");
            }
        }

        sb.append(sep).append("\n");
        sb.append(center("Cam on quy khach va hen gap lai!", cols)).append("\n\n\n");

        // Quy tắc bảo mật két tiền: chỉ mở két trên RECEIPT bản gốc (không phải PRE_BILL và không phải BẢN IN LẠI)
        boolean kickDrawer = !isPreBill && !model.isReprint() && model.isOpenCashDrawer();
        String plain = sb.toString();
        byte[] raw = wrapEscPos(plain, kickDrawer);
        String html = buildSimpleHtml(plain, paperWidth.getWidthMm(), isPreBill ? "Phiếu tạm tính" : "Hóa đơn thanh toán");
        return new RenderedPrintPayload(plain, html, Base64.getEncoder().encodeToString(raw), 1);
    }

    private RenderedPrintPayload renderCashDrawerOnly() {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ESC_INIT);
        out.writeBytes(ESC_CASH_DRAWER_KICK);
        return new RenderedPrintPayload(
                "[COMMAND] OPEN_CASH_DRAWER",
                "",
                Base64.getEncoder().encodeToString(out.toByteArray()),
                0
        );
    }

    private RenderedPrintPayload renderTestPage(PrintRenderModel model, PaperWidth paperWidth) {
        int cols = paperWidth.getLineChars();
        String sep = "=".repeat(cols);
        Instant now = model.getPrintedAt() != null ? model.getPrintedAt() : Instant.now();

        StringBuilder sb = new StringBuilder();
        sb.append(sep).append("\n");
        sb.append(center("KIEM TRA MAY IN", cols)).append("\n");
        sb.append(sep).append("\n");
        appendWrapped(sb, "May in: " + safe(model.getPrinterName(), "Thermal Printer"), cols);
        appendWrapped(sb, "Ket noi: " + safe(model.getConnectionSummary(), "LAN"), cols);
        appendWrapped(sb, "Kho giay: " + paperWidth.name() + " (" + cols + " ky tu)", cols);
        appendWrapped(sb, "Thoi gian: " + VN_TIME_FMT.format(now), cols);
        sb.append(sep).append("\n\n\n");

        String plain = sb.toString();
        byte[] raw = wrapEscPos(plain, false);
        String html = buildSimpleHtml(plain, paperWidth.getWidthMm(), "Kiểm tra máy in");
        return new RenderedPrintPayload(plain, html, Base64.getEncoder().encodeToString(raw), 1);
    }

    private String buildTsplCupLabel(
            int widthMm, int heightMm, String headerRef, String cupIndex,
            String title, String optionsSummary, String note, String timeStr,
            boolean isReprint, int copyNumber) {
        StringBuilder tspl = new StringBuilder();
        tspl.append("SIZE ").append(widthMm).append(" mm,").append(heightMm).append(" mm\r\n");
        tspl.append("GAP 2 mm,0 mm\r\n");
        tspl.append("DIRECTION 1\r\n");
        tspl.append("CLS\r\n");
        tspl.append("TEXT 12,10,\"2\",0,1,1,\"").append(escapeTspl(headerRef + "  [" + cupIndex + "]")).append("\"\r\n");
        int y = 40;
        if (isReprint) {
            tspl.append("TEXT 12,").append(y).append(",\"1\",0,1,1,\"")
                    .append(escapeTspl("BAN IN LAI #" + Math.max(2, copyNumber))).append("\"\r\n");
            y += 24;
        }
        tspl.append("TEXT 12,").append(y).append(",\"2\",0,1,1,\"").append(escapeTspl(truncate(title, 26))).append("\"\r\n");
        y += 30;
        if (optionsSummary != null && !optionsSummary.isBlank()) {
            tspl.append("TEXT 12,").append(y).append(",\"1\",0,1,1,\"+ ").append(escapeTspl(truncate(optionsSummary, 30))).append("\"\r\n");
            y += 24;
        }
        if (note != null && !note.isBlank()) {
            tspl.append("TEXT 12,").append(y).append(",\"1\",0,1,1,\"* ").append(escapeTspl(truncate(note, 30))).append("\"\r\n");
            y += 24;
        }
        tspl.append("TEXT 12,").append(Math.min(y + 6, 200)).append(",\"1\",0,1,1,\"").append(escapeTspl(timeStr)).append("\"\r\n");
        tspl.append("PRINT 1,1\r\n");
        return tspl.toString();
    }

    private byte[] wrapEscPos(String text, boolean openCashDrawer) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ESC_INIT);
        out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
        out.writeBytes(ESC_CUT);
        if (openCashDrawer) {
            out.writeBytes(ESC_CASH_DRAWER_KICK);
        }
        return out.toByteArray();
    }

    private String reprintBanner(int copyNumber) {
        int displayCopy = Math.max(2, copyNumber);
        return "*** BAN IN LAI (LAN " + displayCopy + ") ***";
    }

    private void appendWrapped(StringBuilder sb, String text, int cols) {
        if (text == null || text.isEmpty()) {
            return;
        }
        int start = 0;
        while (start < text.length()) {
            int end = Math.min(start + cols, text.length());
            sb.append(text, start, end).append("\n");
            start = end;
        }
    }

    private String center(String text, int cols) {
        if (text == null) return "";
        if (text.length() >= cols) return text.substring(0, cols);
        int leftPad = (cols - text.length()) / 2;
        return " ".repeat(leftPad) + text;
    }

    private String leftRight(String left, String right, int cols) {
        String l = left != null ? left : "";
        String r = right != null ? right : "";
        int space = cols - l.length() - r.length();
        if (space >= 1) {
            return l + " ".repeat(space) + r;
        }
        int maxLeft = Math.max(1, cols - r.length() - 1);
        String trimmedLeft = l.length() > maxLeft ? l.substring(0, maxLeft) : l;
        return trimmedLeft + " " + r;
    }

    private String formatMoney(NumberFormat nf, BigDecimal value) {
        return nf.format(value != null ? value : BigDecimal.ZERO);
    }

    private String safe(String value, String fallback) {
        return (value != null && !value.isBlank()) ? value : fallback;
    }

    private String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max);
    }

    private String escapeTspl(String s) {
        return s == null ? "" : s.replace("\"", "'").replace("\r", " ").replace("\n", " ");
    }

    private String escapeHtml(String s) {
        return s == null ? "" : s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private String buildSimpleHtml(String plainText, int widthMm, String title) {
        return "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><title>" + escapeHtml(title) + "</title>"
                + "<style>@page { size: " + widthMm + "mm auto; margin: 2mm; } "
                + "body { font-family: monospace; font-size: 12px; margin: 0; width: " + widthMm + "mm; } "
                + "pre { margin: 0; white-space: pre-wrap; word-break: break-word; }</style></head>"
                + "<body><pre>" + escapeHtml(plainText) + "</pre></body></html>";
    }
}
