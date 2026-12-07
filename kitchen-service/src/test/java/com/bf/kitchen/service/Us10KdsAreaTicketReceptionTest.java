package com.bf.kitchen.service;

import com.bf.common.exception.ForbiddenException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.common.security.InternalAuthFilter;
import com.bf.kitchen.dto.request.AssignStaffRequest;
import com.bf.kitchen.dto.request.CancelKitchenItemDto;
import com.bf.kitchen.dto.request.CreatePrepAreaRequest;
import com.bf.kitchen.dto.request.ItemDto;
import com.bf.kitchen.dto.request.KitchenEventDto;
import com.bf.kitchen.dto.request.ModifyKitchenItemDto;
import com.bf.kitchen.dto.request.MoveTableKitchenDto;
import com.bf.kitchen.dto.request.PartDto;
import com.bf.kitchen.dto.response.KdsStationHealthResponse;
import com.bf.kitchen.dto.response.KdsStationSyncResponse;
import com.bf.kitchen.dto.response.KitchenTicketResponse;
import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.entity.enums.KitchenItemStatus;
import com.bf.kitchen.entity.enums.KitchenTicketStatus;
import com.bf.kitchen.internal.controller.InternalKitchenReceiverController;
import com.bf.kitchen.internal.dto.KitchenReceiveItemDto;
import com.bf.kitchen.internal.dto.KitchenReceiveRequest;
import com.bf.kitchen.repository.KitchenInboxRepository;
import com.bf.kitchen.repository.StaffPrepAreaAssignmentRepository;
import com.bf.kitchen.websocket.KitchenEventPublisher;
import com.bf.kitchen.websocket.KitchenRealtimeEvent;
import com.bf.kitchen.websocket.KitchenWebSocketAuthChannelInterceptor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.MessageBuilder;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

@SpringBootTest
@ActiveProfiles("test")
class Us10KdsAreaTicketReceptionTest {

    @Autowired
    private KitchenTicketService kitchenTicketService;

    @Autowired
    private PrepAreaService prepAreaService;

    @Autowired
    private StaffAssignmentService staffAssignmentService;

    @Autowired
    private InternalKitchenReceiverController internalReceiverController;

    @Autowired
    private KdsStationHealthService stationHealthService;

    @Autowired
    private StaffPrepAreaAssignmentRepository staffAssignmentRepository;

    @MockitoBean
    private KitchenEventPublisher eventPublisher;

    @MockitoSpyBean
    private KitchenInboxRepository inboxRepository;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private UUID kitchenAreaId;
    private UUID barAreaId;

    @BeforeEach
    void setUp() {
        doReturn(1).when(inboxRepository).acquireReceiptLock(anyLong());
        TenantContextHolder.setTenantId(tenantId);
        TenantContextHolder.setBranchId(branchId);
        InternalAuthFilter.setAuthenticationContext(UUID.randomUUID().toString(), "OWNER");
        stationHealthService.clearLocalHeartbeats();

        PrepAreaResponse kitchenArea = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BEP_NONG", "Bếp Nóng", "Epson Bếp", "192.168.1.200", 9100, null, true, 1),
                branchId
        );
        PrepAreaResponse barArea = prepAreaService.createPrepArea(
                new CreatePrepAreaRequest("BAR", "Quầy Bar", "Xprinter Bar", "192.168.1.201", 9100, null, false, 2),
                branchId
        );
        kitchenAreaId = kitchenArea.id();
        barAreaId = barArea.id();
        clearInvocations(eventPublisher);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
        stationHealthService.clearLocalHeartbeats();
    }

    @Test
    @DisplayName("TC-US10-01: Đơn đa khu vực tách riêng Bếp (1 Phở bò) và Bar (2 Trà sữa Tắc); "
            + "mỗi KDS chỉ thấy phần mình, Thu ngân thấy toàn bộ")
    void shouldRouteMultiAreaOrderAndEnforceStationVisibility() {
        UUID orderId = UUID.randomUUID();
        UUID batchId = UUID.randomUUID();
        UUID tableId = UUID.randomUUID();

        // Mark both stations online via heartbeat
        kitchenTicketService.recordStationHeartbeat(branchId, kitchenAreaId, "kds-bep-01", "ONLINE");
        kitchenTicketService.recordStationHeartbeat(branchId, barAreaId, "kds-bar-01", "ONLINE");

        // Send Pho Bo to Kitchen station via InternalKitchenReceiverController with full catalog metadata
        UUID phoItemId = UUID.randomUUID();
        UUID phoTicketId = UUID.randomUUID();
        Map<String, Object> phoQuote = Map.of(
                "variantId", UUID.randomUUID().toString(),
                "productName", "Phở bò tái nạm",
                "variantName", "Tô lớn",
                "options", List.of(Map.of("optionGroupName", "Hành", "optionName", "Không hành"))
        );
        internalReceiverController.receive(
                "kitchen-internal-secret",
                tenantId,
                branchId,
                new KitchenEventDto(
                        UUID.randomUUID(), orderId, batchId, phoTicketId, kitchenAreaId, Instant.now(),
                        List.of(new PartDto(
                                UUID.randomUUID(), phoItemId, phoTicketId, 1, null, Instant.now(), null)),
                        List.of(new ItemDto(phoItemId, phoQuote, 1, "Ít béo", "QUEUED", Instant.now(), null, null, null)),
                        tableId, "Bàn 05", "ORD-0001"
                )
        );

        // Send 2 Tra Sua Tac to Bar station
        UUID teaItemId = UUID.randomUUID();
        UUID teaTicketId = UUID.randomUUID();
        Map<String, Object> teaQuote = Map.of(
                "variantId", UUID.randomUUID().toString(),
                "productName", "Trà sữa Tắc",
                "variantName", "Size L",
                "options", List.of(
                        Map.of("optionGroupName", "Đường", "optionName", "50% đường"),
                        Map.of("optionGroupName", "Topping", "optionName", "Trân châu trắng")
                )
        );
        internalReceiverController.receive(
                "kitchen-internal-secret",
                tenantId,
                branchId,
                new KitchenEventDto(
                        UUID.randomUUID(), orderId, batchId, teaTicketId, barAreaId, Instant.now(),
                        List.of(new PartDto(
                                UUID.randomUUID(), teaItemId, teaTicketId, 2, null, Instant.now(), null)),
                        List.of(new ItemDto(teaItemId, teaQuote, 2, "Ít đá", "QUEUED", Instant.now(), null, null, null)),
                        tableId, "Bàn 05", "ORD-0001"
                )
        );

        // KDS Kitchen sees only Pho Bo with full metadata
        List<KitchenTicketResponse> kitchenTickets = kitchenTicketService.getTickets(branchId, kitchenAreaId, null);
        assertThat(kitchenTickets).hasSize(1);
        assertThat(kitchenTickets.getFirst().getTableName()).isEqualTo("Bàn 05");
        assertThat(kitchenTickets.getFirst().getOrderCode()).isEqualTo("ORD-0001");
        assertThat(kitchenTickets.getFirst().isFallbackPrintTriggered()).isFalse();
        assertThat(kitchenTickets.getFirst().getItems()).hasSize(1);
        assertThat(kitchenTickets.getFirst().getItems().getFirst().getProductName()).isEqualTo("Phở bò tái nạm");
        assertThat(kitchenTickets.getFirst().getItems().getFirst().getVariantName()).isEqualTo("Tô lớn");
        assertThat(kitchenTickets.getFirst().getItems().getFirst().getOptionsSummary()).contains("Không hành");

        // KDS Bar sees only 2 Tra Sua Tac with topping & note
        List<KitchenTicketResponse> barTickets = kitchenTicketService.getTickets(branchId, barAreaId, null);
        assertThat(barTickets).hasSize(1);
        assertThat(barTickets.getFirst().getItems().getFirst().getProductName()).isEqualTo("Trà sữa Tắc");
        assertThat(barTickets.getFirst().getItems().getFirst().getQuantity()).isEqualTo(2);
        assertThat(barTickets.getFirst().getItems().getFirst().getOptionsSummary()).contains("50% đường").contains("Trân châu trắng");
        assertThat(barTickets.getFirst().getItems().getFirst().getNote()).isEqualTo("Ít đá");

        // Cashier sees ALL tickets of the order across both Kitchen & Bar
        List<KitchenTicketResponse> allOrderTickets = kitchenTicketService.getTicketsByOrderId(branchId, orderId);
        assertThat(allOrderTickets).hasSize(2);

        // Verify NEW_TICKET WebSocket events carried full ticket snapshot & sound alert
        ArgumentCaptor<KitchenRealtimeEvent> eventCaptor = ArgumentCaptor.forClass(KitchenRealtimeEvent.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(eventCaptor.capture());
        List<KitchenRealtimeEvent> newTicketEvents = eventCaptor.getAllValues().stream()
                .filter(e -> "NEW_TICKET".equals(e.getEventType()))
                .toList();
        assertThat(newTicketEvents).hasSize(2);
        assertThat(newTicketEvents).allSatisfy(e -> {
            assertThat(e.isHasSoundAlert()).isTrue();
            assertThat(e.getTicket()).isNotNull();
            assertThat(e.getTicket().getItems()).isNotEmpty();
        });
    }

    @Test
    @DisplayName("TC-US10-02: Phân quyền QĐ-11 trên REST và WebSocket — Nhân viên Bar không xem/subscribe được phiếu của Bếp")
    void shouldEnforceQd11StationIsolationOnRestAndWebSocket() {
        UUID baristaUserId = UUID.randomUUID();
        staffAssignmentService.assignStaff(new AssignStaffRequest(baristaUserId, List.of(barAreaId)), branchId);

        // Receive 1 ticket for Kitchen and 1 for Bar
        kitchenTicketService.receiveTicket(branchId, buildSimpleTicketRequest(kitchenAreaId, "Phở bò"));
        kitchenTicketService.receiveTicket(branchId, buildSimpleTicketRequest(barAreaId, "Trà sữa Tắc"));

        // Authenticate as KITCHEN role barista assigned only to Bar
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(baristaUserId.toString(), null,
                        List.of(new SimpleGrantedAuthority("ROLE_KITCHEN")))
        );

        // Requesting Bar succeeds
        assertThat(kitchenTicketService.getTickets(branchId, barAreaId, null)).hasSize(1);
        // Omitting prepAreaId auto-scopes to Bar only
        assertThat(kitchenTicketService.getTickets(branchId, null, null))
                .hasSize(1)
                .allMatch(t -> t.getPrepAreaId().equals(barAreaId));
        // Requesting Kitchen throws 403 Forbidden
        assertThatThrownBy(() -> kitchenTicketService.getTickets(branchId, kitchenAreaId, null))
                .isInstanceOfAny(ForbiddenException.class, AccessDeniedException.class);

        // WebSocket SUBSCRIBE check via interceptor
        var interceptor = new KitchenWebSocketAuthChannelInterceptor(staffAssignmentRepository);
        Map<String, Object> sessionAttrs = new HashMap<>();
        sessionAttrs.put(KitchenWebSocketAuthChannelInterceptor.SESSION_TENANT_ID, tenantId);
        sessionAttrs.put(KitchenWebSocketAuthChannelInterceptor.SESSION_BRANCH_ID, branchId);
        sessionAttrs.put(KitchenWebSocketAuthChannelInterceptor.SESSION_USER_ID, baristaUserId.toString());
        sessionAttrs.put(KitchenWebSocketAuthChannelInterceptor.SESSION_ROLE, "KITCHEN");

        StompHeaderAccessor barSub = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        barSub.setDestination("/topic/tenants/" + tenantId + "/branches/" + branchId + "/prep-areas/" + barAreaId);
        barSub.setSessionAttributes(sessionAttrs);
        Message<?> barMsg = MessageBuilder.createMessage(new byte[0], barSub.getMessageHeaders());
        assertThat(interceptor.preSend(barMsg, mock(MessageChannel.class))).isNotNull();

        StompHeaderAccessor kitchenSub = StompHeaderAccessor.create(StompCommand.SUBSCRIBE);
        kitchenSub.setDestination("/topic/tenants/" + tenantId + "/branches/" + branchId + "/prep-areas/" + kitchenAreaId);
        kitchenSub.setSessionAttributes(sessionAttrs);
        Message<?> kitchenMsg = MessageBuilder.createMessage(new byte[0], kitchenSub.getMessageHeaders());
        assertThatThrownBy(() -> interceptor.preSend(kitchenMsg, mock(MessageChannel.class)))
                .isInstanceOf(AccessDeniedException.class);
    }

    @Test
    @DisplayName("TC-US10-03: Mất kết nối KDS và kết nối lại (Reconnect Resync) tải đủ phiếu "
            + "chưa hoàn tất theo FIFO, loại trừ phiếu đã SERVED")
    void shouldResyncOnlyUnfinishedTicketsInFifoOrder() {
        Instant t1 = Instant.now().minusSeconds(120);
        Instant t2 = Instant.now().minusSeconds(60);
        Instant t3 = Instant.now().minusSeconds(10);

        var req1 = buildSimpleTicketRequest(barAreaId, "Món 1 (Sẽ SERVED)");
        req1.setCommittedAt(t1);
        kitchenTicketService.receiveTicket(branchId, req1);
        kitchenTicketService.markTicketServed(branchId, req1.getTicketId(), UUID.randomUUID(), "Cashier");

        var req2 = buildSimpleTicketRequest(barAreaId, "Món 2 (QUEUED cũ hơn)");
        req2.setCommittedAt(t2);
        kitchenTicketService.receiveTicket(branchId, req2);

        var req3 = buildSimpleTicketRequest(barAreaId, "Món 3 (QUEUED mới hơn)");
        req3.setCommittedAt(t3);
        kitchenTicketService.receiveTicket(branchId, req3);

        KdsStationSyncResponse sync = kitchenTicketService.syncStationTickets(branchId, barAreaId);
        assertThat(sync.getTotalActiveTickets()).isEqualTo(2);
        assertThat(sync.getActiveTickets())
                .extracting(KitchenTicketResponse::getId)
                .containsExactly(req2.getTicketId(), req3.getTicketId());
        assertThat(sync.getLatestSequenceNo()).isGreaterThan(0L);
        assertThat(sync.getServerTimestamp()).isNotNull();
    }

    @Test
    @DisplayName("TC-US10-04: Món bị hủy/sửa (US-29) & chuyển bàn bắn WebSocket nổi bật, "
            + "cập nhật đúng CANCELLED và hỗ trợ xác nhận cảnh báo")
    void shouldHighlightCancelledModifiedItemsAndTableMoveOnKds() {
        UUID orderId = UUID.randomUUID();
        UUID ticketId = UUID.randomUUID();
        UUID orderItemId = UUID.randomUUID();

        kitchenTicketService.recordStationHeartbeat(branchId, kitchenAreaId, "kds-bep-01", "ONLINE");

        internalReceiverController.receive(
                "kitchen-internal-secret",
                tenantId,
                branchId,
                new KitchenEventDto(
                        UUID.randomUUID(), orderId, UUID.randomUUID(), ticketId, kitchenAreaId, Instant.now(),
                        List.of(new PartDto(
                                UUID.randomUUID(), orderItemId, ticketId, 1, null, Instant.now(), null)),
                        List.of(new ItemDto(
                                orderItemId,
                                Map.of("productName", "Bún bò Huế", "variantId", UUID.randomUUID().toString()),
                                1,
                                "Ít cay",
                                "QUEUED",
                                Instant.now(), null, null, null)),
                        UUID.randomUUID(), "Bàn 02", "ORD-US29"
                )
        );
        clearInvocations(eventPublisher);

        // Modify item (US-29)
        internalReceiverController.modifyItem(
                "kitchen-internal-secret",
                tenantId,
                branchId,
                new ModifyKitchenItemDto(
                        UUID.randomUUID(), orderId, orderItemId, 2, "Không hành, thêm chanh", "Size lớn", "Tăng SL lên 2, không hành"
                )
        );
        KitchenTicketResponse afterMod = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(afterMod.isHasUnacknowledgedAlert()).isTrue();
        assertThat(afterMod.getItems().getFirst().isModified()).isTrue();
        assertThat(afterMod.getItems().getFirst().getQuantity()).isEqualTo(2);
        assertThat(afterMod.getItems().getFirst().getModificationSummary()).contains("Tăng SL lên 2");

        // Move table
        UUID newTableId = UUID.randomUUID();
        internalReceiverController.moveTable(
                "kitchen-internal-secret",
                tenantId,
                branchId,
                new MoveTableKitchenDto(
                        UUID.randomUUID(), orderId, afterMod.getTableId(), newTableId, "Bàn VIP 09"
                )
        );
        KitchenTicketResponse afterMove = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(afterMove.getTableId()).isEqualTo(newTableId);
        assertThat(afterMove.getTableName()).isEqualTo("Bàn VIP 09");

        // Cancel the only item -> Ticket must become CANCELLED (not READY!) and emit ITEM_CANCELLED
        internalReceiverController.cancelItem(
                "kitchen-internal-secret",
                tenantId,
                branchId,
                new CancelKitchenItemDto(
                        UUID.randomUUID(), orderId, orderItemId, "Khách đổi ý"
                )
        );
        KitchenTicketResponse afterCancel = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(afterCancel.getStatus()).isEqualTo(KitchenTicketStatus.CANCELLED);
        assertThat(afterCancel.isHasUnacknowledgedAlert()).isTrue();
        assertThat(afterCancel.getItems().getFirst().getStatus()).isEqualTo(KitchenItemStatus.CANCELLED);
        assertThat(afterCancel.getItems().getFirst().getCancelReason()).isEqualTo("Khách đổi ý");

        // Verify WebSocket events ITEM_MODIFIED, TABLE_MOVED, ITEM_CANCELLED were published
        ArgumentCaptor<KitchenRealtimeEvent> captor = ArgumentCaptor.forClass(KitchenRealtimeEvent.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(KitchenRealtimeEvent::getEventType)
                .contains("ITEM_MODIFIED", "TABLE_MOVED", "ITEM_CANCELLED");

        // Acknowledge alert clears unacknowledged flag
        kitchenTicketService.acknowledgeItemAlert(branchId, afterCancel.getItems().getFirst().getId(), UUID.randomUUID());
        KitchenTicketResponse afterAck = kitchenTicketService.getTicketById(branchId, ticketId);
        assertThat(afterAck.isHasUnacknowledgedAlert()).isFalse();
        assertThat(afterAck.getItems().getFirst().getAlertAcknowledgedAt()).isNotNull();
    }

    @Test
    @DisplayName("TC-US10-05: Phương án dự phòng — Khi KDS khu vực offline, phiếu mới tự bật cờ fallbackPrintTriggered và phát cảnh báo")
    void shouldTriggerFallbackPrintWhenKdsStationIsOffline() {
        // No heartbeat recorded for kitchenAreaId -> station is OFFLINE
        KdsStationHealthResponse healthBefore = kitchenTicketService.getStationHealth(branchId, kitchenAreaId);
        assertThat(healthBefore.isOnline()).isFalse();
        assertThat(healthBefore.isFallbackPrintRecommended()).isTrue();

        var offlineReq = buildSimpleTicketRequest(kitchenAreaId, "Cơm tấm sườn");
        kitchenTicketService.receiveTicket(branchId, offlineReq);

        KitchenTicketResponse savedOffline = kitchenTicketService.getTicketById(branchId, offlineReq.getTicketId());
        assertThat(savedOffline.isFallbackPrintTriggered()).isTrue();

        ArgumentCaptor<KitchenRealtimeEvent> captor = ArgumentCaptor.forClass(KitchenRealtimeEvent.class);
        verify(eventPublisher, atLeastOnce()).publishEvent(captor.capture());
        assertThat(captor.getAllValues())
                .extracting(KitchenRealtimeEvent::getEventType)
                .contains("KDS_FALLBACK_PRINT_REQUIRED");

        // After heartbeat arrives -> station ONLINE -> subsequent ticket does NOT trigger fallback print
        KdsStationHealthResponse healthAfter = kitchenTicketService.recordStationHeartbeat(
                branchId, kitchenAreaId, "kds-tablet-01", "ONLINE");
        assertThat(healthAfter.isOnline()).isTrue();

        var onlineReq = buildSimpleTicketRequest(kitchenAreaId, "Bún chả");
        kitchenTicketService.receiveTicket(branchId, onlineReq);
        assertThat(kitchenTicketService.getTicketById(branchId, onlineReq.getTicketId()).isFallbackPrintTriggered()).isFalse();
    }

    private KitchenReceiveRequest buildSimpleTicketRequest(UUID targetPrepAreaId, String productName) {
        return KitchenReceiveRequest.builder()
                .eventId(UUID.randomUUID())
                .orderId(UUID.randomUUID())
                .batchId(UUID.randomUUID())
                .ticketId(UUID.randomUUID())
                .prepAreaId(targetPrepAreaId)
                .orderType("DINE_IN")
                .tableName("Bàn 01")
                .items(List.of(KitchenReceiveItemDto.builder()
                        .orderItemId(UUID.randomUUID())
                        .productName(productName)
                        .variantId(UUID.randomUUID())
                        .quantity(1)
                        .build()))
                .build();
    }
}
