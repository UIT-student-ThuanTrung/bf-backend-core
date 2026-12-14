package com.bf.kitchen.service;

import com.bf.common.exception.BadRequestException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.kitchen.repository.KitchenTicketItemRepository;
import com.bf.kitchen.dto.request.CreatePrepAreaRequest;
import com.bf.kitchen.dto.response.KitchenMetricsSummary;
import com.bf.kitchen.dto.response.KitchenTicketItemResponse;
import com.bf.kitchen.dto.response.KitchenTicketResponse;
import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.dto.response.UndoItemStatusResponse;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenOrderType;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.internal.dto.KitchenDurableAck;
import com.bf.kitchen.internal.dto.KitchenReceiveItemDto;
import com.bf.kitchen.internal.dto.KitchenReceiveRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.core.context.SecurityContextHolder;
import com.bf.common.security.InternalAuthFilter;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
@ActiveProfiles("test")
class KitchenTicketIntegrationTest {

    @Autowired
    private KitchenTicketService kitchenTicketService;

    @Autowired
    private KitchenTicketItemRepository itemRepository;

    @Autowired
    private PrepAreaService prepAreaService;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private UUID prepAreaId;

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(tenantId);
        TenantContextHolder.setBranchId(branchId);
        InternalAuthFilter.setAuthenticationContext(UUID.randomUUID().toString(), "OWNER");

        // Tạo khu vực chế biến mặc định cho chi nhánh
        PrepAreaResponse barArea = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BAR_MAIN", "Quầy Pha Chế Bar", null, null, null, null, true, 1),
                branchId
        );
        prepAreaId = barArea.id();
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("TC-01: Tiếp nhận phiếu từ order-service (Dine-in) và kiểm tra tính Idempotent qua eventId")
    void shouldReceiveTicketAndEnforceIdempotency() {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(eventId)
                .orderId(orderId)
                .batchId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .orderType("DINE_IN")
                .tableName("Bàn 05")
                .items(List.of(
                        KitchenReceiveItemDto.builder()
                                .orderItemId(UUID.randomUUID())
                                .productName("Trà sữa Tắc")
                                .variantId(UUID.randomUUID())
                                .quantity(2)
                                .optionsSummary("70% đường, Ít đá")
                                .note("Không lấy ống hút nhựa")
                                .build(),
                        KitchenReceiveItemDto.builder()
                                .orderItemId(UUID.randomUUID())
                                .productName("Cà phê Muối")
                                .variantId(UUID.randomUUID())
                                .quantity(1)
                                .build()
                ))
                .build();

        // Lần 1: Nhận phiếu thành công
        KitchenDurableAck ack1 = kitchenTicketService.receiveTicket(branchId, request);
        assertThat(ack1.durable()).isTrue();
        assertThat(ack1.eventId()).isEqualTo(eventId);

        // Kiểm tra dữ liệu được lưu
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(ticket).isNotNull();
        assertThat(ticket.getOrderType()).isEqualTo(KitchenOrderType.DINE_IN);
        assertThat(ticket.getStatus()).isEqualTo(KitchenTicketStatus.QUEUED);
        assertThat(ticket.getTableName()).isEqualTo("Bàn 05");
        assertThat(ticket.getItems()).hasSize(2);
        assertThat(ticket.getItems().get(0).getProductName()).isEqualTo("Trà sữa Tắc");
        assertThat(ticket.getItems().get(0).getStatus()).isEqualTo(KitchenItemStatus.QUEUED);

        // Lần 2: Gửi lại cùng eventId -> Vẫn trả về durable ACK nhưng không tạo trùng vé
        KitchenDurableAck ack2 = kitchenTicketService.receiveTicket(branchId, request);
        assertThat(ack2.durable()).isTrue();
        assertThat(ack2.eventId()).isEqualTo(eventId);

        List<KitchenTicketResponse> allTickets = kitchenTicketService.getTickets(branchId, prepAreaId, null);
        assertThat(allTickets).hasSize(1);
    }

    @Test
    @DisplayName("TC-02: Cập nhật trạng thái chế biến 1 chạm (Mới -> Đang làm -> Hoàn tất)")
    void shouldProgressStatusInOneTouch() {
        UUID eventId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();
        UUID orderItemId = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(eventId)
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .items(List.of(
                        KitchenReceiveItemDto.builder()
                                .orderItemId(orderItemId)
                                .productName("Trà sữa Tắc")
                                .variantId(UUID.randomUUID())
                                .quantity(1)
                                .build()
                ))
                .build();

        kitchenTicketService.receiveTicket(branchId, request);
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        UUID ticketItemId = ticket.getItems().get(0).getId();

        // Chạm lần 1: QUEUED -> IN_PROGRESS
        KitchenTicketItemResponse step1 = kitchenTicketService.transitionItemStatus(
                branchId, ticketItemId, null, UUID.randomUUID(), "Barista Minh");
        assertThat(step1.getStatus()).isEqualTo(KitchenItemStatus.IN_PROGRESS);
        assertThat(step1.getPreviousStatus()).isEqualTo(KitchenItemStatus.QUEUED);
        assertThat(step1.getStartedAt()).isNotNull();
        assertThat(step1.getCompletedAt()).isNull();

        // Chạm lần 2: IN_PROGRESS -> DONE
        KitchenTicketItemResponse step2 = kitchenTicketService.transitionItemStatus(
                branchId, ticketItemId, null, UUID.randomUUID(), "Barista Minh");
        assertThat(step2.getStatus()).isEqualTo(KitchenItemStatus.DONE);
        assertThat(step2.getPreviousStatus()).isEqualTo(KitchenItemStatus.IN_PROGRESS);
        assertThat(step2.getCompletedAt()).isNotNull();

        // Kiểm tra vé tự động chuyển sang READY khi tất cả món hoàn tất
        KitchenTicketResponse updatedTicket = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(updatedTicket.getStatus()).isEqualTo(KitchenTicketStatus.READY);
        assertThat(updatedTicket.getCompletedAt()).isNotNull();
    }

    @Test
    @DisplayName("TC-03: Chạm trực tiếp từ QUEUED sang DONE trong 1 thao tác")
    void shouldJumpDirectlyFromQueuedToDone() {
        UUID eventId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(eventId)
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .items(List.of(
                        KitchenReceiveItemDto.builder()
                                .orderItemId(UUID.randomUUID())
                                .productName("Bánh Tiramisu")
                                .variantId(UUID.randomUUID())
                                .quantity(1)
                                .build()
                ))
                .build();

        kitchenTicketService.receiveTicket(branchId, request);
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        UUID ticketItemId = ticket.getItems().get(0).getId();

        // 1 chạm trực tiếp chuyển sang DONE
        KitchenTicketItemResponse item = kitchenTicketService.transitionItemStatus(
                branchId, ticketItemId, KitchenItemStatus.DONE, UUID.randomUUID(), "Bếp Trưởng");

        assertThat(item.getStatus()).isEqualTo(KitchenItemStatus.DONE);
        assertThat(item.getPreviousStatus()).isEqualTo(KitchenItemStatus.QUEUED);
        assertThat(item.getStartedAt()).isNotNull();
        assertThat(item.getCompletedAt()).isNotNull();

        // Ticket cũng READY
        KitchenTicketResponse updatedTicket = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(updatedTicket.getStatus()).isEqualTo(KitchenTicketStatus.READY);
    }

    @Test
    void kitchenUndoCannotRestoreOrderCancellation() {
        UUID line = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        UUID ticket = UUID.randomUUID();
        kitchenTicketService.receiveTicket(branchId, KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID()).orderId(order).ticketId(ticket).prepAreaId(prepAreaId)
                .items(List.of(KitchenReceiveItemDto.builder().orderItemId(line)
                        .productName("Trà").variantId(UUID.randomUUID()).quantity(1).build()))
                .build());
        UUID part = kitchenTicketService.getTicketById(branchId, ticket).getItems().getFirst().getId();
        var cancelled = itemRepository.findById(part).orElseThrow();
        cancelled.setPreviousStatus(cancelled.getStatus());
        cancelled.setStatus(KitchenItemStatus.CANCELLED);
        cancelled.setCancelledAt(Instant.now());
        cancelled.setLastStatusChangedAt(cancelled.getCancelledAt());
        itemRepository.saveAndFlush(cancelled);

        assertThatThrownBy(() -> kitchenTicketService.undoItemStatus(branchId, part, null, null))
                .isInstanceOf(BadRequestException.class).hasMessageContaining("cancellations");
        assertThat(kitchenTicketService.getTicketById(branchId, ticket).getItems().getFirst().getStatus())
                .isEqualTo(KitchenItemStatus.CANCELLED);
    }

    @Test
    @DisplayName("TC-04: Hoàn tác trạng thái (Undo) trong vài giây khi chạm nhầm")
    void shouldUndoStatusTransitionSuccessfully() {
        UUID eventId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(eventId)
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .items(List.of(
                        KitchenReceiveItemDto.builder()
                                .orderItemId(UUID.randomUUID())
                                .productName("Trà Đào Cam Sả")
                                .variantId(UUID.randomUUID())
                                .quantity(1)
                                .build()
                ))
                .build();

        kitchenTicketService.receiveTicket(branchId, request);
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        UUID ticketItemId = ticket.getItems().get(0).getId();

        // 1. Chuyển sang DONE (chạm nhầm)
        kitchenTicketService.transitionItemStatus(
                branchId, ticketItemId, KitchenItemStatus.DONE, UUID.randomUUID(), "Barista");

        // Ticket lúc này READY
        assertThat(kitchenTicketService.getTicketById(branchId, ticketId).getStatus())
                .isEqualTo(KitchenTicketStatus.READY);

        // 2. Kích hoạt Undo
        UndoItemStatusResponse undoResult = kitchenTicketService.undoItemStatus(
                branchId, ticketItemId, UUID.randomUUID(), "Barista");

        assertThat(undoResult.getCurrentStatus()).isEqualTo(KitchenItemStatus.QUEUED);
        assertThat(undoResult.getPreviousStatus()).isEqualTo(KitchenItemStatus.DONE);

        // Kiểm tra sau khi hoàn tác: completedAt bị xóa và ticket quay về QUEUED (vì tất cả món đều là QUEUED)
        KitchenTicketResponse revertedTicket = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(revertedTicket.getItems().get(0).getStatus()).isEqualTo(KitchenItemStatus.QUEUED);
        assertThat(revertedTicket.getItems().get(0).getCompletedAt()).isNull();
        assertThat(revertedTicket.getStatus()).isEqualTo(KitchenTicketStatus.QUEUED);
        assertThat(revertedTicket.getStartedAt()).isNull();
    }

    @Test
    @DisplayName("TC-05: Thu ngân đánh dấu 'Đã phục vụ' (SERVED) để đóng vòng đời món")
    void shouldMarkItemAsServed() {
        UUID eventId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(eventId)
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .items(List.of(
                        KitchenReceiveItemDto.builder()
                                .orderItemId(UUID.randomUUID())
                                .productName("Matcha Latte")
                                .variantId(UUID.randomUUID())
                                .quantity(1)
                                .build()
                ))
                .build();

        kitchenTicketService.receiveTicket(branchId, request);
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        UUID ticketItemId = ticket.getItems().get(0).getId();

        // Thử đánh dấu SERVED khi món vẫn đang QUEUED -> Thất bại
        assertThatThrownBy(() -> kitchenTicketService.markItemServed(
                branchId, ticketItemId, UUID.randomUUID(), "Thu ngân Lan"
        )).isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Only items in DONE status can be marked as SERVED");

        // Hoàn tất món (DONE)
        kitchenTicketService.transitionItemStatus(branchId, ticketItemId, KitchenItemStatus.DONE, null, null);

        // Đánh dấu SERVED thành công
        KitchenTicketItemResponse servedItem = kitchenTicketService.markItemServed(
                branchId, ticketItemId, UUID.randomUUID(), "Thu ngân Lan");

        assertThat(servedItem.getStatus()).isEqualTo(KitchenItemStatus.SERVED);
        assertThat(servedItem.getServedAt()).isNotNull();

        // Cả vé chuyển sang SERVED
        KitchenTicketResponse servedTicket = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(servedTicket.getStatus()).isEqualTo(KitchenTicketStatus.SERVED);
        assertThat(servedTicket.getServedAt()).isNotNull();
    }

    @Test
    @DisplayName("TC-06: Tiếp nhận đơn mang đi (Takeaway) kèm số gọi món (queueNo)")
    void shouldHandleTakeawayTicketWithQueueNumber() {
        UUID eventId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(eventId)
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .orderType("TAKEAWAY")
                .queueNo("A12")
                .items(List.of(
                        KitchenReceiveItemDto.builder()
                                .orderItemId(UUID.randomUUID())
                                .productName("Cà phê Đen mang đi")
                                .variantId(UUID.randomUUID())
                                .quantity(2)
                                .build()
                ))
                .build();

        kitchenTicketService.receiveTicket(branchId, request);

        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(ticket.getOrderType()).isEqualTo(KitchenOrderType.TAKEAWAY);
        assertThat(ticket.getQueueNo()).isEqualTo("A12");
        assertThat(ticket.getTicketNumber()).isEqualTo("#M-A12");
    }

    @Test
    @DisplayName("TC-07: Thống kê số liệu tổng quan KDS (Metrics Summary)")
    void shouldCalculateMetricsSummaryCorrectly() {
        // Tạo vé 1: QUEUED
        kitchenTicketService.receiveTicket(branchId, KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .ticketId(UUID.randomUUID())
                .prepAreaId(prepAreaId)
                .items(List.of(KitchenReceiveItemDto.builder()
                        .orderItemId(UUID.randomUUID())
                        .variantId(UUID.randomUUID())
                        .productName("Món 1")
                        .quantity(1)
                        .build()))
                .build());

        // Tạo vé 2: DONE / READY
        UUID ticket2Id = UUID.randomUUID();
        kitchenTicketService.receiveTicket(branchId, KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .ticketId(ticket2Id)
                .prepAreaId(prepAreaId)
                .items(List.of(KitchenReceiveItemDto.builder()
                        .orderItemId(UUID.randomUUID())
                        .variantId(UUID.randomUUID())
                        .productName("Món 2")
                        .quantity(1)
                        .build()))
                .build());
        KitchenTicketResponse ticket2 = kitchenTicketService.getTicketById(branchId, ticket2Id);
        kitchenTicketService.transitionItemStatus(branchId, ticket2.getItems().get(0).getId(), KitchenItemStatus.DONE, null, null);

        KitchenMetricsSummary summary = kitchenTicketService.getMetricsSummary(branchId);
        assertThat(summary).isNotNull();
        assertThat(summary.getTotalQueuedTickets()).isEqualTo(1);
        assertThat(summary.getTotalReadyTickets()).isEqualTo(1);
    }

    @Test
    @DisplayName("TC-08: Từ chối tiếp nhận phiếu khi danh sách món (items) rỗng hoặc null")
    void shouldRejectWhenItemsListIsEmpty() {
        UUID eventId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(eventId)
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .items(List.of())
                .build();

        assertThatThrownBy(() -> kitchenTicketService.receiveTicket(branchId, request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Ticket must contain at least one item");
    }

    @Test
    @DisplayName("TC-09: Từ chối tiếp nhận món khi thiếu variantId")
    void shouldRejectWhenMissingVariantId() {
        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .ticketId(UUID.randomUUID())
                .prepAreaId(prepAreaId)
                .items(List.of(KitchenReceiveItemDto.builder()
                        .orderItemId(UUID.randomUUID())
                        .productName("Trà sữa")
                        .quantity(1)
                        .build()))
                .build();

        assertThatThrownBy(() -> kitchenTicketService.receiveTicket(branchId, request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Valid variantId is required");
    }

    @Test
    @DisplayName("TC-10: Từ chối tiếp nhận món khi thiếu orderItemId")
    void shouldRejectWhenMissingOrderItemId() {
        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .ticketId(UUID.randomUUID())
                .prepAreaId(prepAreaId)
                .items(List.of(KitchenReceiveItemDto.builder()
                        .variantId(UUID.randomUUID())
                        .productName("Trà sữa")
                        .quantity(1)
                        .build()))
                .build();

        assertThatThrownBy(() -> kitchenTicketService.receiveTicket(branchId, request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Item orderItemId is required");
    }

    @Test
    @DisplayName("TC-11: Chuyển trạng thái vé sang IN_PROGRESS khi 1 món DONE và món còn lại QUEUED")
    void shouldSetTicketInProgressWhenOneItemIsDone() {
        UUID ticketId = UUID.randomUUID();
        UUID item1Id = UUID.randomUUID();
        UUID item2Id = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .items(List.of(
                        KitchenReceiveItemDto.builder().orderItemId(item1Id)
                                .variantId(UUID.randomUUID()).productName("Món Nguội").quantity(1).build(),
                        KitchenReceiveItemDto.builder().orderItemId(item2Id)
                                .variantId(UUID.randomUUID()).productName("Món Nấu").quantity(1).build()
                ))
                .build();

        kitchenTicketService.receiveTicket(branchId, request);
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        UUID ticketItem1Id = ticket.getItems().get(0).getId();

        // 1 món hoàn tất trực tiếp (DONE), món kia vẫn QUEUED
        kitchenTicketService.transitionItemStatus(branchId, ticketItem1Id, KitchenItemStatus.DONE, null, null);

        KitchenTicketResponse updatedTicket = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(updatedTicket.getStatus()).isEqualTo(KitchenTicketStatus.IN_PROGRESS);
        assertThat(updatedTicket.getStartedAt()).isNotNull();
    }

    @Test
    @DisplayName("TC-12: Hoàn tác trạng thái món từ SERVED về DONE cập nhật lại vé từ SERVED về READY")
    void shouldRevertTicketFromServedToReadyWhenUndoingServedItem() {
        UUID ticketId = UUID.randomUUID();
        UUID item1Id = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .items(List.of(
                        KitchenReceiveItemDto.builder().orderItemId(item1Id)
                                .variantId(UUID.randomUUID()).productName("Món Ăn").quantity(1).build()
                ))
                .build();

        kitchenTicketService.receiveTicket(branchId, request);
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        UUID ticketItemId = ticket.getItems().get(0).getId();

        // Chuyển sang DONE -> READY
        kitchenTicketService.transitionItemStatus(branchId, ticketItemId, KitchenItemStatus.DONE, null, null);
        // Chuyển sang SERVED -> Ticket SERVED
        kitchenTicketService.markItemServed(branchId, ticketItemId, null, null);
        assertThat(kitchenTicketService.getTicketById(branchId, ticketId).getStatus()).isEqualTo(KitchenTicketStatus.SERVED);

        // Undo lại từ SERVED về DONE
        kitchenTicketService.undoItemStatus(branchId, ticketItemId, null, null);
        KitchenTicketResponse revertedTicket = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(revertedTicket.getItems().get(0).getStatus()).isEqualTo(KitchenItemStatus.DONE);
        assertThat(revertedTicket.getStatus()).isEqualTo(KitchenTicketStatus.READY);
    }

    @Test
    @DisplayName("TC-13: Từ chối tiếp nhận món khi thiếu productName (không fallback sang variantName)")
    void shouldRejectWhenMissingProductName() {
        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .ticketId(UUID.randomUUID())
                .prepAreaId(prepAreaId)
                .items(List.of(KitchenReceiveItemDto.builder()
                        .orderItemId(UUID.randomUUID())
                        .variantId(UUID.randomUUID())
                        .variantName("Size L")
                        .quantity(1)
                        .build()))
                .build();

        assertThatThrownBy(() -> kitchenTicketService.receiveTicket(branchId, request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Product name is required");
    }

    @Test
    @DisplayName("TC-14: Khi vé chuyển IN_PROGRESS từ Undo, đảm bảo startedAt được gán nếu trước đó null")
    void shouldEnsureTicketStartedAtIsNotNullWhenUndoneToInProgress() {
        UUID ticketId = UUID.randomUUID();
        UUID item1Id = UUID.randomUUID();
        UUID item2Id = UUID.randomUUID();

        KitchenReceiveRequest request = KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .ticketId(ticketId)
                .prepAreaId(prepAreaId)
                .items(List.of(
                        KitchenReceiveItemDto.builder().orderItemId(item1Id)
                                .variantId(UUID.randomUUID()).productName("Bánh 1").quantity(1).build(),
                        KitchenReceiveItemDto.builder().orderItemId(item2Id)
                                .variantId(UUID.randomUUID()).productName("Bánh 2").quantity(1).build()
                ))
                .build();

        kitchenTicketService.receiveTicket(branchId, request);
        KitchenTicketResponse ticket = kitchenTicketService.getTicketById(branchId, ticketId);
        UUID ticketItem1Id = ticket.getItems().get(0).getId();
        UUID ticketItem2Id = ticket.getItems().get(1).getId();

        // 1. Chuyển Item 1 sang IN_PROGRESS rồi sang DONE
        kitchenTicketService.transitionItemStatus(branchId, ticketItem1Id, KitchenItemStatus.IN_PROGRESS, null, null);
        kitchenTicketService.transitionItemStatus(branchId, ticketItem1Id, KitchenItemStatus.DONE, null, null);

        // 2. Chuyển Item 2 sang DONE -> Vé chuyển sang READY
        kitchenTicketService.transitionItemStatus(branchId, ticketItem2Id, KitchenItemStatus.IN_PROGRESS, null, null);
        kitchenTicketService.transitionItemStatus(branchId, ticketItem2Id, KitchenItemStatus.DONE, null, null);
        assertThat(kitchenTicketService.getTicketById(branchId, ticketId).getStatus()).isEqualTo(KitchenTicketStatus.READY);

        // 3. Hoàn tác Item 2 từ DONE về IN_PROGRESS -> Vé quay về IN_PROGRESS
        kitchenTicketService.undoItemStatus(branchId, ticketItem2Id, null, null);
        KitchenTicketResponse revertedTicket = kitchenTicketService.getTicketById(branchId, ticketId);

        assertThat(revertedTicket.getStatus()).isEqualTo(KitchenTicketStatus.IN_PROGRESS);
        assertThat(revertedTicket.getStartedAt()).isNotNull();
        assertThat(revertedTicket.getCompletedAt()).isNull();
    }
}
