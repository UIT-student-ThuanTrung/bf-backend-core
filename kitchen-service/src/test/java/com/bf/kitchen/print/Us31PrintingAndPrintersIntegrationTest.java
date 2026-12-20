package com.bf.kitchen.print;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ConflictException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.dto.request.CreatePrepAreaRequest;
import com.bf.kitchen.dto.request.UpdatePrepAreaRequest;
import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.print.dto.request.CreateBranchPrinterRequest;
import com.bf.kitchen.print.dto.request.InternalCreateOrderPrintJobRequest;
import com.bf.kitchen.print.dto.response.BranchPrinterResponse;
import com.bf.kitchen.print.dto.response.PrintAuditLogResponse;
import com.bf.kitchen.print.dto.response.PrintJobResponse;
import com.bf.kitchen.print.enums.PaperWidth;
import com.bf.kitchen.print.enums.PrintAuditAction;
import com.bf.kitchen.print.enums.PrintDocumentType;
import com.bf.kitchen.print.enums.PrintJobStatus;
import com.bf.kitchen.print.enums.PrinterConnectionType;
import com.bf.kitchen.print.enums.PrinterHealthStatus;
import com.bf.kitchen.print.enums.PrinterProtocol;
import com.bf.kitchen.print.enums.PrinterRole;
import com.bf.kitchen.print.formatter.PrintRenderModel;
import com.bf.kitchen.print.formatter.ThermalPrintFormatter;
import com.bf.kitchen.print.service.BranchPrinterService;
import com.bf.kitchen.print.service.PrintDispatchLockService;
import com.bf.kitchen.print.service.PrintJobService;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.PrepAreaService;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.verify;

@SpringBootTest
@ActiveProfiles("test")
class Us31PrintingAndPrintersIntegrationTest {

    @Autowired
    private BranchPrinterService branchPrinterService;

    @Autowired
    private PrintJobService printJobService;

    @Autowired
    private PrintDispatchLockService dispatchLockService;

    @Autowired
    private PrepAreaService prepAreaService;

    @Autowired
    private PrepAreaRepository prepAreaRepository;

    @Autowired
    private KitchenTicketRepository ticketRepository;

    @MockitoBean
    private KitchenEventPublisher eventPublisher;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID actorId = UUID.randomUUID();
    private PrepArea barArea;

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(tenantId);
        TenantContextHolder.setBranchId(branchId);
        dispatchLockService.clearLocalLocks();

        PrepAreaResponse created = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BAR_31", "Quầy Bar", null, null, null, null, true, 1),
                branchId
        );
        barArea = prepAreaRepository.findByIdAndBranchId(created.id(), branchId).orElseThrow();
        clearInvocations(eventPublisher);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        dispatchLockService.clearLocalLocks();
    }

    @Test
    @DisplayName("TC-US31-01: Cấu hình máy in LAN/USB/Bluetooth (58mm/80mm/Tem ly), validate kết nối và bảo vệ máy dự phòng")
    void shouldManagePrintersAndValidateFallbackConstraints() {
        // LAN without IP rejected
        assertThatThrownBy(() -> branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Bad LAN", PrinterRole.KITCHEN, null, PrinterConnectionType.LAN,
                null, 9100, null, PaperWidth.MM_80, PrinterProtocol.ESC_POS, false, 1, null, false
        ))).isInstanceOf(BadRequestException.class);

        // Fallback Bluetooth 58mm printer
        BranchPrinterResponse fallback58 = branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Backup BT 58mm", PrinterRole.CASHIER_RECEIPT, null, PrinterConnectionType.BLUETOOTH,
                null, null, "BT:AA:BB:CC:DD:EE", PaperWidth.MM_58, PrinterProtocol.ESC_POS, false, 1, null, false
        ));

        // Primary LAN 80mm Cashier printer pointing to fallback58
        BranchPrinterResponse primary80 = branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Quầy Thu Ngân 80mm", PrinterRole.CASHIER_RECEIPT, null, PrinterConnectionType.LAN,
                "192.168.1.100", 9100, null, PaperWidth.MM_80, PrinterProtocol.ESC_POS, true, 1, fallback58.getId(), false
        ));

        assertThat(primary80.getFallbackPrinterId()).isEqualTo(fallback58.getId());
        assertThat(primary80.isCashDrawerEnabled()).isTrue();

        // Deleting a printer referenced as fallback is blocked
        assertThatThrownBy(() -> branchPrinterService.deletePrinter(branchId, fallback58.getId()))
                .isInstanceOf(ConflictException.class);
    }

    @Test
    void sendsKitchenTicketToSelectedStationPrinter() {
        branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Máy in mặc định", PrinterRole.KITCHEN, null, PrinterConnectionType.LAN,
                "192.168.1.110", 9100, null, PaperWidth.MM_80, PrinterProtocol.ESC_POS, false, 1, null, false));
        var selected = branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Máy in quầy bar", PrinterRole.BAR, null, PrinterConnectionType.LAN,
                "192.168.1.111", 9100, null, PaperWidth.MM_80, PrinterProtocol.ESC_POS, false, 1, null, false));
        var request = new UpdatePrepAreaRequest(null, null, null, null, null, null, null, null, null,
                selected.getId(), false);

        assertThat(prepAreaService.updatePrepArea(barArea.getId(), request, branchId).printerId())
                .isEqualTo(selected.getId());
        KitchenTicket ticket = saveBarTicketWithDrinks();
        var job = printJobService.createKitchenTicketPrintJob(branchId, ticket.getId(), null, null, actorId, "Cashier");
        assertThat(job.getPrinterId()).isEqualTo(selected.getId());
    }

    @Test
    @DisplayName("TC-US31-02: Tem ly in tách riêng từng ly (1/3, 2/3, 3/3) với chuẩn TSPL & HTML")
    void shouldSplitCupLabelsPerIndividualCup() {
        branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Xprinter Tem Ly", PrinterRole.CUP_LABEL, barArea.getId(), PrinterConnectionType.USB,
                null, null, "USB:0483:5743", PaperWidth.LABEL_40X30, PrinterProtocol.TSPL, false, 1, null, false
        ));

        KitchenTicket ticket = saveBarTicketWithDrinks();
        PrintJobResponse labelJob = printJobService.createCupLabelPrintJob(
                branchId, ticket.getId(), null, null, actorId, "Cashier A");

        assertThat(labelJob.getDocumentType()).isEqualTo(PrintDocumentType.CUP_LABEL);
        assertThat(labelJob.getPlainTextContent())
                .contains("Ly 1/3")
                .contains("Ly 2/3")
                .contains("Ly 3/3")
                .contains("Trà sữa Tắc")
                .contains("Trân châu trắng")
                .contains("Hồng trà chanh");

        String decodedTspl = new String(Base64.getDecoder().decode(labelJob.getRawCommandBase64()), StandardCharsets.UTF_8);
        assertThat(decodedTspl).contains("SIZE 40 mm,30 mm").contains("[1/3]").contains("[2/3]").contains("[3/3]");
        assertThat(labelJob.getHtmlContent()).contains("cup-label");
    }

    @Test
    @DisplayName("TC-US31-03: Hóa đơn tiền mặt mở két lần đầu; in lại tự gắn BẢN IN LẠI, KHÔNG mở két và ghi audit log")
    void shouldOpenCashDrawerOnlyOnOriginalCashReceiptAndAutoDetectReprint() {
        BranchPrinterResponse cashierPrinter = branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Quầy Chính 80mm", PrinterRole.CASHIER_RECEIPT, null, PrinterConnectionType.LAN,
                "192.168.1.50", 9100, null, PaperWidth.MM_80, PrinterProtocol.ESC_POS, true, 1, null, false
        ));

        UUID orderId = UUID.randomUUID();
        PrintRenderModel receiptModel = PrintRenderModel.builder()
                .orderCode("ORD-TEST-31")
                .tableName("Bàn 08")
                .cashierName("Thu ngân Lan")
                .netAmount(new BigDecimal("92593"))
                .vatAmount(new BigDecimal("7407"))
                .totalPayable(new BigDecimal("100000"))
                .paidTotal(new BigDecimal("100000"))
                .cashReceived(new BigDecimal("200000"))
                .changeDue(new BigDecimal("100000"))
                .items(List.of(PrintRenderModel.PrintLineItem.builder()
                        .productName("Phở bò đặc biệt")
                        .quantity(2)
                        .unitPrice(new BigDecimal("50000"))
                        .lineTotal(new BigDecimal("100000"))
                        .build()))
                .payments(List.of(PrintRenderModel.PrintPaymentLine.builder()
                        .paymentMethod("CASH")
                        .amount(new BigDecimal("100000"))
                        .build()))
                .build();

        // 1st print (original) -> opens cash drawer
        PrintJobResponse firstPrint = printJobService.createOrderDocumentPrintJob(branchId,
                new InternalCreateOrderPrintJobRequest(
                        PrintDocumentType.RECEIPT, orderId, cashierPrinter.getId(),
                        true, false, null, actorId, "Thu ngân Lan", receiptModel
                ));
        assertThat(firstPrint.isReprint()).isFalse();
        assertThat(firstPrint.getCopyNumber()).isEqualTo(1);
        assertThat(firstPrint.isOpenCashDrawer()).isTrue();
        byte[] firstBytes = Base64.getDecoder().decode(firstPrint.getRawCommandBase64());
        assertThat(endsWith(firstBytes, ThermalPrintFormatter.ESC_CASH_DRAWER_KICK)).isTrue();

        // Mark 1st print as PRINTED
        printJobService.acknowledgeJob(branchId, firstPrint.getId(), actorId, "Bridge-01");

        // 2nd print -> auto-detected REPRINT, banner added, NO cash drawer kick!
        PrintJobResponse secondPrint = printJobService.createOrderDocumentPrintJob(branchId,
                new InternalCreateOrderPrintJobRequest(
                        PrintDocumentType.RECEIPT, orderId, cashierPrinter.getId(),
                        true, false, "Khách làm mất bill", actorId, "Thu ngân Lan", receiptModel
                ));
        assertThat(secondPrint.isReprint()).isTrue();
        assertThat(secondPrint.getCopyNumber()).isEqualTo(2);
        assertThat(secondPrint.isOpenCashDrawer()).isFalse();
        assertThat(secondPrint.getPlainTextContent()).contains("*** BAN IN LAI (LAN 2) ***");
        byte[] secondBytes = Base64.getDecoder().decode(secondPrint.getRawCommandBase64());
        assertThat(endsWith(secondBytes, ThermalPrintFormatter.ESC_CASH_DRAWER_KICK)).isFalse();

        // Manual cash drawer open writes DRAWER_OPENED audit log
        printJobService.openCashDrawer(branchId, cashierPrinter.getId(), "Đổi tiền lẻ", actorId, "Thu ngân Lan");

        List<PrintAuditLogResponse> logs = printJobService.listAuditLogs(branchId, null, null, null);
        assertThat(logs)
                .extracting(PrintAuditLogResponse::getAction)
                .contains(PrintAuditAction.CREATED, PrintAuditAction.PRINTED, PrintAuditAction.REPRINTED, PrintAuditAction.DRAWER_OPENED);
    }

    @Test
    @DisplayName("TC-US31-04: Chống in trùng Redis lock, giữ hàng đợi khi máy in lỗi, cảnh báo POS và chuyển máy in dự phòng 58mm")
    void shouldLockDispatchHandleFailureAndRerouteToFallback58mmPrinter() {
        BranchPrinterResponse fallback58 = branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Dự Phòng Bar 58mm", PrinterRole.BAR, barArea.getId(), PrinterConnectionType.USB,
                null, null, "USB:BACKUP:58", PaperWidth.MM_58, PrinterProtocol.ESC_POS, false, 1, null, false
        ));
        BranchPrinterResponse primary80 = branchPrinterService.createPrinter(branchId, new CreateBranchPrinterRequest(
                "Chính Bar 80mm", PrinterRole.BAR, barArea.getId(), PrinterConnectionType.LAN,
                "192.168.1.150", 9100, null, PaperWidth.MM_80, PrinterProtocol.ESC_POS, false, 1, fallback58.getId(), false
        ));

        KitchenTicket ticket = saveBarTicketWithDrinks();
        PrintJobResponse job = printJobService.createKitchenTicketPrintJob(
                branchId, ticket.getId(), primary80.getId(), null, actorId, "Cashier A");
        assertThat(job.getPaperWidth()).isEqualTo(PaperWidth.MM_80);
        assertThat(job.getPlainTextContent()).contains("=".repeat(48));

        // Claim by bridge-1 succeeds; concurrent claim by bridge-2 fails with 409 Conflict
        PrintJobResponse claimed = printJobService.claimJob(branchId, job.getId(), "bridge-1", actorId, "Bridge 1");
        assertThat(claimed.getStatus()).isEqualTo(PrintJobStatus.DISPATCHING);
        assertThatThrownBy(() -> printJobService.claimJob(branchId, job.getId(), "bridge-2", actorId, "Bridge 2"))
                .isInstanceOf(ConflictException.class);

        // Printer runs out of paper -> job held as FAILED, printer marked PAPER_OUT, WebSocket alert fired
        PrintJobResponse failed = printJobService.failJob(
                branchId, job.getId(), "PAPER_OUT", "Hết giấy nhiệt tại Quầy Bar", actorId, "Bridge 1");
        assertThat(failed.getStatus()).isEqualTo(PrintJobStatus.FAILED);
        assertThat(failed.getRetryCount()).isEqualTo(1);
        assertThat(branchPrinterService.getPrinterById(branchId, primary80.getId()).getHealthStatus())
                .isEqualTo(PrinterHealthStatus.PAPER_OUT);

        ArgumentCaptor<KitchenRealtimeEvent> alertCaptor = ArgumentCaptor.forClass(KitchenRealtimeEvent.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(alertCaptor.capture());
        assertThat(alertCaptor.getAllValues())
                .anySatisfy(ev -> {
                    assertThat(ev.getEventType()).isEqualTo(KitchenEventPublisher.EVENT_PRINT_JOB_FAILED);
                    assertThat(ev.getFallbackPrinterId()).isEqualTo(fallback58.getId());
                });

        // Reroute to default fallback 58mm printer -> re-rendered to 32 chars/line!
        PrintJobResponse rerouted = printJobService.rerouteJob(
                branchId, job.getId(), null, "Chuyển sang máy dự phòng 58mm", actorId, "Cashier A");
        assertThat(rerouted.getId()).isNotEqualTo(job.getId());
        assertThat(rerouted.getPrinterId()).isEqualTo(fallback58.getId());
        assertThat(rerouted.getOriginalPrinterId()).isEqualTo(primary80.getId());
        assertThat(rerouted.getPaperWidth()).isEqualTo(PaperWidth.MM_58);
        assertThat(rerouted.getPlainTextContent()).contains("=".repeat(32));
        assertThat(rerouted.getPlainTextContent()).doesNotContain("=".repeat(48));

        // Original failed job is marked REROUTED
        assertThat(printJobService.getJobById(branchId, job.getId()).getStatus()).isEqualTo(PrintJobStatus.REROUTED);
    }

    private KitchenTicket saveBarTicketWithDrinks() {
        UUID orderId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();
        KitchenTicket ticket = KitchenTicket.builder()
                .id(ticketId)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .batchId(orderId)
                .prepArea(barArea)
                .eventId(UUID.randomUUID())
                .ticketNumber("#B-31001")
                .orderType(KitchenOrderType.DINE_IN)
                .tableName("Bàn 05")
                .status(KitchenTicketStatus.QUEUED)
                .receivedAt(Instant.now())
                .build();

        ticket.getItems().add(KitchenTicketItem.builder()
                .ticket(ticket)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .orderItemId(UUID.randomUUID())
                .productName("Trà sữa Tắc")
                .variantId(UUID.randomUUID())
                .variantName("Size L")
                .quantity(2)
                .optionsSummary("50% đường, Trân châu trắng")
                .note("Ít đá")
                .status(KitchenItemStatus.QUEUED)
                .receivedAt(Instant.now())
                .build());

        ticket.getItems().add(KitchenTicketItem.builder()
                .ticket(ticket)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .orderItemId(UUID.randomUUID())
                .productName("Hồng trà chanh")
                .variantId(UUID.randomUUID())
                .variantName("Size M")
                .quantity(1)
                .status(KitchenItemStatus.QUEUED)
                .receivedAt(Instant.now())
                .build());

        return ticketRepository.save(ticket);
    }

    private boolean endsWith(byte[] data, byte[] suffix) {
        if (data.length < suffix.length) {
            return false;
        }
        int offset = data.length - suffix.length;
        for (int i = 0; i < suffix.length; i++) {
            if (data[offset + i] != suffix[i]) {
                return false;
            }
        }
        return true;
    }
}
