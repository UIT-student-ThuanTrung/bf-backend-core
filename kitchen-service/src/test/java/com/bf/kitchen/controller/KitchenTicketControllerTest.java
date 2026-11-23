package com.bf.kitchen.controller;

import org.springframework.security.access.AccessDeniedException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.entity.KitchenTicket;
import com.bf.kitchen.entity.KitchenTicketItem;
import com.bf.kitchen.entity.PrepArea;
import com.bf.kitchen.entity.StaffPrepAreaAssignment;
import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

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
    private PrepArea prepArea;
    private final UUID actorId = UUID.randomUUID();
    @Autowired private StaffPrepAreaAssignmentRepository assignments;

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(tenantId);
        TenantContextHolder.setBranchId(branchId);

        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(actorId.toString(), null,
                        List.of(new SimpleGrantedAuthority("ROLE_KITCHEN")))
        );

        prepArea = prepAreaRepository.save(PrepArea.builder()
                .tenantId(tenantId)
                .branchId(branchId)
                .areaCode("KITCHEN-TEST")
                .areaName("Bếp Nóng Test")
                .printerName("Printer-Kitchen")
                .build());
        assignments.saveAndFlush(StaffPrepAreaAssignment.builder().tenantId(tenantId).branchId(branchId)
                .userId(actorId).prepArea(prepArea).build());
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("US-31: Print ticket formats receipt slip, ESC/POS commands, reprint flag, and enforces branch isolation")
    void testPrintTicketAndBranchIsolation() {
        UUID ticketId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();

        KitchenTicket ticket = KitchenTicket.builder()
                .id(ticketId)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .batchId(orderId)
                .prepArea(prepArea)
                .orderType(KitchenOrderType.DINE_IN)
                .queueNo("B01")
                .status(KitchenTicketStatus.QUEUED)
                .build();

        KitchenTicketItem item = KitchenTicketItem.builder()
                .ticket(ticket)
                .tenantId(tenantId)
                .branchId(branchId)
                .orderId(orderId)
                .partId(UUID.randomUUID())
                .orderItemId(UUID.randomUUID())
                .quantity(1)
                .productName("Cà Phê Sữa Đá")
                .note("Ít ngọt")
                .status(KitchenItemStatus.QUEUED)
                .build();

        ticket.getItems().add(item);
        ticketRepository.save(ticket);

        // First print
        var print1 = ticketService.printTicket(branchId, ticketId, false);
        assertThat(print1.getPrintContent()).contains("PHIẾU CHẾ BIẾN");
        assertThat(print1.getPrintContent()).contains("Cà Phê Sữa Đá");
        assertThat(print1.getPrintContent()).contains("Ít ngọt");
        assertThat(print1.isReprint()).isFalse();
        assertThat(print1.getEscPosBase64()).isNotBlank();

        // Reprint
        var print2 = ticketService.printTicket(branchId, ticketId, true);
        assertThat(print2.getPrintContent()).contains("*** BẢN IN LẠI ***");
        assertThat(print2.isReprint()).isTrue();

        // Cross-branch isolation
        UUID otherBranchId = UUID.randomUUID();
        assertThatThrownBy(() -> ticketService.printTicket(otherBranchId, ticketId, false))
                .isInstanceOf(AccessDeniedException.class);
    }
}
