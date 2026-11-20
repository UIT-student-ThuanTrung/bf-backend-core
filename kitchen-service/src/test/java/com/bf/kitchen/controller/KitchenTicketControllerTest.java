package com.bf.kitchen.controller;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.dto.request.OutOfStockRequest;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.repository.KitchenTicketRepository;
import com.bf.kitchen.repository.PrepAreaRepository;
import com.bf.kitchen.service.KitchenTicketService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class KitchenTicketControllerTest {

    @Autowired
    private KitchenTicketService ticketService;

    @Autowired
    private KitchenTicketRepository ticketRepository;

    @Autowired
    private PrepAreaRepository prepAreaRepository;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private UUID prepAreaId;

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(tenantId);
        TenantContextHolder.setBranchId(branchId);

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("kitchen-staff", null,
                        List.of(new SimpleGrantedAuthority("ROLE_KITCHEN")))
        );

        PrepArea prepArea = PrepArea.builder()
                .tenantId(tenantId)
                .branchId(branchId)
                .areaCode("KITCHEN-TEST")
                .areaName("Bếp Nóng Test")
                .printerName("Printer-Kitchen")
                .build();
        prepAreaId = prepAreaRepository.save(prepArea).getId();
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("US-10 & US-11: KDS lists tickets and advances item progress 1-touch")
    void testListAndAdvanceTickets() {
        UUID ticketId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        KitchenTicket ticket = KitchenTicket.builder()
                .ticketId(ticketId)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .batchId(orderId)
                .prepAreaId(prepAreaId)
                .orderType("DINE_IN")
                .status("QUEUED")
                .build();

        KitchenTicketItem item1 = KitchenTicketItem.builder()
                .ticket(ticket)
                .tenantId(tenantId)
                .partId(UUID.randomUUID())
                .orderItemId(UUID.randomUUID())
                .quantity(2)
                .itemName("Phở Bò Tái")
                .status("QUEUED")
                .build();

        ticket.getItems().add(item1);
        ticketRepository.save(ticket);

        // 1. List active tickets
        var activeList = ticketService.getTickets(branchId, prepAreaId, "QUEUED");
        assertThat(activeList).isNotEmpty();
        assertThat(activeList.stream().anyMatch(t -> t.getTicketId().equals(ticketId))).isTrue();

        UUID itemId = activeList.getFirst().getItems().getFirst().getId();

        // 2. Advance to IN_PROGRESS
        var inProgressTicket = ticketService.advanceItemProgress(ticketId, itemId, branchId);
        assertThat(inProgressTicket.getStatus()).isEqualTo("IN_PROGRESS");
        assertThat(inProgressTicket.getItems().getFirst().getStatus()).isEqualTo("IN_PROGRESS");

        // 3. Advance to DONE
        var doneTicket = ticketService.advanceItemProgress(ticketId, itemId, branchId);
        assertThat(doneTicket.getStatus()).isEqualTo("DONE");
        assertThat(doneTicket.getItems().getFirst().getStatus()).isEqualTo("DONE");
    }

    @Test
    @DisplayName("US-31: Print ticket formats receipt slip and ESC/POS commands with reprint flag")
    void testPrintTicket() {
        UUID ticketId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        KitchenTicket ticket = KitchenTicket.builder()
                .ticketId(ticketId)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .batchId(orderId)
                .prepAreaId(prepAreaId)
                .orderType("DINE_IN")
                .queueNo("B01")
                .status("QUEUED")
                .build();

        KitchenTicketItem item = KitchenTicketItem.builder()
                .ticket(ticket)
                .tenantId(tenantId)
                .partId(UUID.randomUUID())
                .orderItemId(UUID.randomUUID())
                .quantity(1)
                .itemName("Cà Phê Sữa Đá")
                .note("Ít ngọt")
                .status("QUEUED")
                .build();

        ticket.getItems().add(item);
        ticketRepository.save(ticket);

        // First print
        var print1 = ticketService.printTicket(ticketId, branchId, false);
        assertThat(print1.getPrintContent()).contains("PHIẾU CHẾ BIẾN");
        assertThat(print1.getPrintContent()).contains("Cà Phê Sữa Đá");
        assertThat(print1.getPrintContent()).contains("Ít ngọt");
        assertThat(print1.isReprint()).isFalse();
        assertThat(print1.getEscPosBase64()).isNotBlank();

        // Reprint
        var print2 = ticketService.printTicket(ticketId, branchId, true);
        assertThat(print2.getPrintContent()).contains("*** BẢN IN LẠI ***");
        assertThat(print2.isReprint()).isTrue();
    }

    @Test
    @DisplayName("US-12: Report out of stock from KDS, list, and restore")
    void testOutOfStockLifecycle() {
        UUID productId = UUID.randomUUID();
        UUID staffId = UUID.randomUUID();

        // 1. Report out of stock
        var reported = ticketService.reportOutOfStock(
                OutOfStockRequest.builder()
                        .productId(productId)
                        .productName("Cà Phê Trứng")
                        .reason("Hết trứng gà")
                        .build(),
                branchId,
                staffId
        );
        assertThat(reported.getProductId()).isEqualTo(productId);
        assertThat(reported.getProductName()).isEqualTo("Cà Phê Trứng");

        // 2. Query list
        var outList = ticketService.getOutOfStockProducts(branchId);
        assertThat(outList.stream().anyMatch(p -> p.getProductId().equals(productId))).isTrue();

        // 3. Restore
        ticketService.restoreOutOfStock(productId, branchId);
        var restoredList = ticketService.getOutOfStockProducts(branchId);
        assertThat(restoredList.stream().anyMatch(p -> p.getProductId().equals(productId))).isFalse();
    }
}
