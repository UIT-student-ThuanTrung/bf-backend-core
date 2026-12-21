package com.bf.table.service;

import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.json.JsonMapper;
import com.bf.table.dto.request.TableEventRequest;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.dto.request.CreateAreaRequest;
import com.bf.table.dto.request.CreateTableRequest;
import com.bf.table.internal.dto.InternalTableSyncRequest;
import com.bf.table.dto.request.TablePositionItem;
import com.bf.table.dto.request.UpdateAreaRequest;
import com.bf.table.dto.request.UpdateTablePositionsRequest;
import com.bf.table.dto.request.UpdateTableRequest;
import com.bf.table.dto.response.AreaResponse;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.dto.response.TableOverviewResponse;
import com.bf.table.dto.response.TableQrResponse;
import com.bf.table.entity.enums.TableShape;
import com.bf.table.entity.enums.TableStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest
@ActiveProfiles("test")
class TableServiceIntegrationTest {

    @Test
    void paymentProjectionStaysOccupiedUntilReleaseAndOldEventsCannotFreeNewClaim() {
        var area = areaService.createArea(new CreateAreaRequest("AR50", "Lifecycle", 1), branchId);
        var table = tableService.createTable(new CreateTableRequest(area.id(), "AR50", "Lifecycle", 4, 0, 0), branchId);
        UUID firstOrder = UUID.randomUUID();
        UUID nextOrder = UUID.randomUUID();
        Instant now = Instant.parse("2026-11-28T00:00:00Z");
        var occupied = new TableEventRequest(UUID.randomUUID(), table.id(), firstOrder,
                1, 1, "OCCUPIED", now, new BigDecimal("87000"));
        var paid = new TableEventRequest(UUID.randomUUID(), table.id(), firstOrder,
                1, 2, "OCCUPIED", now.plusSeconds(90));
        var released = new TableEventRequest(UUID.randomUUID(), table.id(), firstOrder,
                2, 3, "AVAILABLE", now);
        assertThat(tableService.receiveTableEvent(occupied, tenantId, branchId).durable()).isTrue();
        tableService.receiveTableEvent(paid, tenantId, branchId);
        assertThat(tableService.getTableById(table.id(), branchId).occupiedAt()).isEqualTo(now);
        assertThat(tableService.verifyTable(table.id(), tenantId, branchId).status()).isEqualTo("OCCUPIED");
        assertThat(tableService.getTableById(table.id(), branchId).currentAmount()).isEqualByComparingTo("87000");
        tableService.receiveTableEvent(released, tenantId, branchId);
        assertThat(tableService.getTableById(table.id(), branchId).currentAmount()).isZero();
        assertThat(tableService.verifyTable(table.id(), tenantId, branchId).status()).isEqualTo("AVAILABLE");
        tableService.receiveTableEvent(new TableEventRequest(UUID.randomUUID(), table.id(), nextOrder,
                3, 2, "OCCUPIED", now, new BigDecimal("64000")), tenantId, branchId);
        tableService.receiveTableEvent(occupied, tenantId, branchId);
        assertThat(tableService.getTableById(table.id(), branchId).currentAmount()).isEqualByComparingTo("64000");
        tableService.receiveTableEvent(released, tenantId, branchId);
        tableService.receiveTableEvent(paid, tenantId, branchId);
        assertThat(tableService.getTableById(table.id(), branchId).occupiedAt()).isEqualTo(now);
        // Same-epoch lower-version AVAILABLE must also be ignored.
        tableService.receiveTableEvent(new TableEventRequest(UUID.randomUUID(), table.id(), firstOrder,
                3, 1, "AVAILABLE", now), tenantId, branchId);
        var current = tableService.getTableById(table.id(), branchId);
        assertThat(current.status()).isEqualTo(TableStatus.OCCUPIED);
        assertThat(current.currentOrderId()).isEqualTo(nextOrder);
    }

    @Autowired
    private TableService tableService;

    @Autowired
    private AreaService areaService;

    @MockitoBean
    private StringRedisTemplate stringRedisTemplate;

    @MockitoBean
    private TableRealtimePublisher tableRealtimePublisher;

    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        TenantContextHolder.setTenantId(tenantId);
        TenantContextHolder.setBranchId(branchId);
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
        SecurityContextHolder.clearContext();
    }

    @Test
    @DisplayName("TC-01: Tạo khu vực, tạo bàn và lấy snapshot sơ đồ bàn (Overview) chính xác")
    void shouldCreateAreaAndTablesAndGetOverview() {
        // 1. Tạo khu vực Tầng 1
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-TANG1", "Tầng 1", 1),
                branchId
        );
        assertThat(area).isNotNull();
        assertThat(area.tenantId()).isEqualTo(tenantId);
        assertThat(area.branchId()).isEqualTo(branchId);
        assertThat(area.areaCode()).isEqualTo("KV-TANG1");

        // 2. Tạo Bàn 01 và Bàn 02 trong Tầng 1
        DiningTableResponse table1 = tableService.createTable(
                new CreateTableRequest(area.id(), "BAN-01", "Bàn 01", 4, 1, 1),
                branchId
        );
        assertThat(table1.tenantId()).isEqualTo(tenantId);
        assertThat(table1.branchId()).isEqualTo(branchId);
        assertThat(table1.status()).isEqualTo(TableStatus.AVAILABLE);

        DiningTableResponse table2 = tableService.createTable(
                new CreateTableRequest(area.id(), "BAN-02", "Bàn 02", 6, 2, 1),
                branchId
        );
        assertThat(table2.status()).isEqualTo(TableStatus.AVAILABLE);

        // 3. Lấy Snapshot Overview
        TableOverviewResponse overview = tableService.getOverview(branchId);
        assertThat(overview.tenantId()).isEqualTo(tenantId);
        assertThat(overview.branchId()).isEqualTo(branchId);
        assertThat(overview.areas()).allSatisfy(a -> {
            assertThat(a.tenantId()).isEqualTo(tenantId);
            assertThat(a.tables()).allSatisfy(t -> assertThat(t.tenantId()).isEqualTo(tenantId));
        });
        assertThat(overview.totalTables()).isGreaterThanOrEqualTo(2L);
        assertThat(overview.availableCount()).isGreaterThanOrEqualTo(2L);
        assertThat(overview.occupiedCount()).isEqualTo(0L);
    }

    @Test
    void lockedTableCopiesAndJsonRetainTenantAndBranch() throws Exception {
        var area = areaService.createArea(new CreateAreaRequest("LOCK-SCOPE", "Lock scope", 3), branchId);
        var table = tableService.createTable(new CreateTableRequest(area.id(), "LOCK-SCOPE", "Lock scope", 2, 0, 0), branchId);
        @SuppressWarnings("unchecked")
        ValueOperations<String, String> values = mock(ValueOperations.class);
        when(stringRedisTemplate.opsForValue()).thenReturn(values);
        when(values.get("table:lock:" + tenantId + ":" + branchId + ":" + table.id())).thenReturn("holder");
        var detail = tableService.getTableById(table.id(), branchId);
        var nested = areaService.getAreas(branchId).stream()
                .filter(a -> a.id().equals(area.id())).findFirst().orElseThrow().tables().getFirst();
        for (var response : List.of(detail, nested)) {
            assertThat(response.isLocked()).isTrue();
            assertThat(response.tenantId()).isEqualTo(tenantId);
            assertThat(response.branchId()).isEqualTo(branchId);
            var mapper = JsonMapper.builder().findAndAddModules().build();
            var json = mapper.readTree(mapper.writeValueAsString(response));
            assertThat(json.path("tenantId").asText()).isEqualTo(tenantId.toString());
            assertThat(json.path("branchId").asText()).isEqualTo(branchId.toString());
        }
    }

    @Test
    @DisplayName("TC-03: Đồng bộ trạng thái bàn qua API nội bộ (order.opened -> OCCUPIED, order.closed -> AVAILABLE)")
    void shouldSyncTableFromOrderServiceSuccessfully() {
        // 1. Tạo khu vực và bàn
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-VIP", "Khu VIP", 2),
                branchId
        );
        DiningTableResponse table = tableService.createTable(
                new CreateTableRequest(area.id(), "BAN-VIP-01", "Bàn VIP 1", 8, 1, 1),
                branchId
        );

        UUID orderId = UUID.randomUUID();
        String orderCode = "HD261029-001";
        BigDecimal amount = new BigDecimal("180000");

        // 2. Đồng bộ khi mở đơn (order.opened) -> OCCUPIED
        DiningTableResponse occupiedResponse = tableService.syncTableFromOrder(
                table.id(),
                new InternalTableSyncRequest(TableStatus.OCCUPIED, orderId, orderCode, amount, Instant.now()),
                branchId
        );

        assertThat(occupiedResponse.status()).isEqualTo(TableStatus.OCCUPIED);
        assertThat(occupiedResponse.currentOrderId()).isEqualTo(orderId);
        assertThat(occupiedResponse.currentOrderCode()).isEqualTo(orderCode);
        assertThat(occupiedResponse.currentAmount()).isEqualByComparingTo(amount);

        // 3. Đồng bộ khi thanh toán xong (order.closed) -> AVAILABLE
        DiningTableResponse availableResponse = tableService.syncTableFromOrder(
                table.id(),
                new InternalTableSyncRequest(TableStatus.AVAILABLE, null, null, BigDecimal.ZERO, null),
                branchId
        );

        assertThat(availableResponse.status()).isEqualTo(TableStatus.AVAILABLE);
        assertThat(availableResponse.currentOrderId()).isNull();
        assertThat(availableResponse.currentOrderCode()).isNull();
        assertThat(availableResponse.currentAmount()).isEqualByComparingTo(BigDecimal.ZERO);
    }

    @Test
    @DisplayName("US-26: Cập nhật thông tin khu vực và sắp xếp thứ tự")
    void shouldUpdateAreaSuccessfully() {
        AreaResponse created = areaService.createArea(
                new CreateAreaRequest("KV-SV", "Sân Vườn Ban Đầu", 5),
                branchId
        );

        AreaResponse updated = areaService.updateArea(
                created.id(),
                new UpdateAreaRequest("Sân Vườn Mát Mẻ", 2, true),
                branchId
        );

        assertThat(updated.areaName()).isEqualTo("Sân Vườn Mát Mẻ");
        assertThat(updated.sortOrder()).isEqualTo(2);
    }

    @Test
    @DisplayName("US-26: Chặn tạo trùng tên khu vực (không phân biệt hoa thường) trong cùng chi nhánh")
    void shouldRejectDuplicateAreaNameInSameBranch() {
        areaService.createArea(
                new CreateAreaRequest("KV-DUP-1", "Tầng 1 Trùng", 8),
                branchId
        );

        assertThatThrownBy(() -> areaService.createArea(
                new CreateAreaRequest("KV-DUP-2", "  tầng 1 trùng  ", 9),
                branchId
        ))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("already exists in this branch");
    }

    @Test
    @DisplayName("US-26: Cập nhật thông tin bàn ăn (Tên, sức chứa, toạ độ)")
    void shouldUpdateTableSuccessfully() {
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-TANG2", "Tầng 2", 3),
                branchId
        );
        DiningTableResponse table = tableService.createTable(
                new CreateTableRequest(area.id(), "B2-01", "Bàn 201", 4, 10, 20),
                branchId
        );

        DiningTableResponse updated = tableService.updateTable(
                table.id(),
                new UpdateTableRequest(null, "Bàn 201 VIP", 6, 15, 25, true),
                branchId
        );

        assertThat(updated.tableName()).isEqualTo("Bàn 201 VIP");
        assertThat(updated.capacity()).isEqualTo(6);
        assertThat(updated.posX()).isEqualTo(15);
        assertThat(updated.posY()).isEqualTo(25);
    }

    @Test
    @DisplayName("US-26: Ngoại lệ - Không được xóa hoặc ẩn bàn khi đang có khách")
    void shouldRejectDeleteTable_WhenTableIsOccupied() {
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-TANG3", "Tầng 3", 4),
                branchId
        );
        DiningTableResponse table = tableService.createTable(
                new CreateTableRequest(area.id(), "B3-01", "Bàn 301", 4, 0, 0),
                branchId
        );

        // Đổi trạng thái sang OCCUPIED
        tableService.syncTableFromOrder(
                table.id(),
                new InternalTableSyncRequest(TableStatus.OCCUPIED, UUID.randomUUID(), "HD-999", BigDecimal.TEN, Instant.now()),
                branchId
        );

        assertThatThrownBy(() -> tableService.deleteTable(table.id(), branchId))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Cannot delete or deactivate table currently in service");
    }

    @Test
    @DisplayName("US-26: Xóa / ẩn bàn thành công khi bàn đang trống (AVAILABLE)")
    void shouldDeleteTableSuccessfully_WhenTableIsAvailable() {
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-TANG4", "Tầng 4", 5),
                branchId
        );
        DiningTableResponse table = tableService.createTable(
                new CreateTableRequest(area.id(), "B4-01", "Bàn 401", 4, 0, 0),
                branchId
        );

        tableService.deleteTable(table.id(), branchId);

        // Sau khi ẩn, bàn không còn xuất hiện trong overview
        TableOverviewResponse overview = tableService.getOverview(branchId);
        boolean exists = overview.areas().stream()
                .flatMap(a -> a.tables().stream())
                .anyMatch(t -> t.id().equals(table.id()));
        assertThat(exists).isFalse();
    }

    @Test
    @DisplayName("US-26: Cập nhật vị trí kéo thả hàng loạt (Batch update layout)")
    void shouldBatchUpdateTablePositionsSuccessfully() {
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-ROOF", "Rooftop", 6),
                branchId
        );
        DiningTableResponse table1 = tableService.createTable(
                new CreateTableRequest(area.id(), "RT-01", "Bàn RT 1", 2, 0, 0),
                branchId
        );
        DiningTableResponse table2 = tableService.createTable(
                new CreateTableRequest(area.id(), "RT-02", "Bàn RT 2", 2, 0, 0),
                branchId
        );

        List<DiningTableResponse> updatedList = tableService.updateTablePositions(
                new UpdateTablePositionsRequest(List.of(
                        new TablePositionItem(table1.id(), 100, 200),
                        new TablePositionItem(table2.id(), 300, 400)
                )),
                branchId
        );

        assertThat(updatedList).hasSize(2);
        assertThat(updatedList.get(0).posX()).isEqualTo(100);
        assertThat(updatedList.get(0).posY()).isEqualTo(200);
        assertThat(updatedList.get(1).posX()).isEqualTo(300);
        assertThat(updatedList.get(1).posY()).isEqualTo(400);
    }

    @Test
    @DisplayName("Floor plan: Batch update persists shape, normalized rotation, and chair transfer capacity")
    void shouldBatchUpdateLayoutVisualFieldsAndChairTransfer() {
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-PLAN", "Main Floor", 10),
                branchId
        );
        DiningTableResponse table1 = tableService.createTable(
                new CreateTableRequest(area.id(), "FP-01", "Bàn FP 1", 4, 0, 0),
                branchId
        );
        DiningTableResponse table2 = tableService.createTable(
                new CreateTableRequest(area.id(), "FP-02", "Bàn FP 2", 4, 200, 0),
                branchId
        );

        List<DiningTableResponse> updatedList = tableService.updateTablePositions(
                new UpdateTablePositionsRequest(List.of(
                        new TablePositionItem(table1.id(), 120, 80, 3, TableShape.RECTANGLE, 45),
                        new TablePositionItem(table2.id(), 360, 80, 5, TableShape.ROUND, -45)
                )),
                branchId
        );

        assertThat(updatedList).hasSize(2);
        assertThat(updatedList.get(0).capacity()).isEqualTo(3);
        assertThat(updatedList.get(0).shape()).isEqualTo(TableShape.RECTANGLE);
        assertThat(updatedList.get(0).rotation()).isEqualTo(45);
        assertThat(updatedList.get(1).capacity()).isEqualTo(5);
        assertThat(updatedList.get(1).shape()).isEqualTo(TableShape.ROUND);
        assertThat(updatedList.get(1).rotation()).isEqualTo(315);
    }

    @Test
    @DisplayName("Floor plan: Reject reducing capacity on an occupied table")
    void shouldRejectReducingChairsOnOccupiedTable() {
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-OCC", "Occupied Floor", 11),
                branchId
        );
        DiningTableResponse occupiedTable = tableService.createTable(
                new CreateTableRequest(area.id(), "OCC-01", "Bàn Đang Ngồi", 4, 0, 0),
                branchId
        );
        tableService.syncTableFromOrder(
                occupiedTable.id(),
                new InternalTableSyncRequest(TableStatus.OCCUPIED, UUID.randomUUID(), "HD-100", BigDecimal.TEN, Instant.now()),
                branchId
        );

        assertThatThrownBy(() -> tableService.updateTablePositions(
                new UpdateTablePositionsRequest(List.of(
                        new TablePositionItem(occupiedTable.id(), 100, 100, 3, TableShape.SQUARE, 0)
                )),
                branchId
        ))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Cannot reduce chairs");
    }

    @Test
    @DisplayName("US-26 (P3): Lấy thông tin mã QR đặt món của bàn")
    void shouldGetTableQrSuccessfully() {
        AreaResponse area = areaService.createArea(
                new CreateAreaRequest("KV-OUT", "Ngoài Trời", 7),
                branchId
        );
        DiningTableResponse table = tableService.createTable(
                new CreateTableRequest(area.id(), "OUT-01", "Bàn Ngoài 1", 4, 0, 0),
                branchId
        );

        TableQrResponse qrResponse = tableService.getTableQr(table.id(), branchId);
        assertThat(qrResponse).isNotNull();
        assertThat(qrResponse.tableId()).isEqualTo(table.id());
        assertThat(qrResponse.tenantId()).isEqualTo(tenantId);
        assertThat(qrResponse.branchId()).isEqualTo(branchId);
        assertThat(qrResponse.tableCode()).isEqualTo("OUT-01");
        assertThat(qrResponse.qrUrl()).contains("OUT-01");
        assertThat(qrResponse.qrPayload()).contains(table.id().toString());
    }

    @Test
    @DisplayName("Security: Reject cross-branch access when CASHIER attempts accessing another branch")
    void shouldRejectCrossBranchAccess_WhenCashierAttemptsDifferentBranch() {
        // Authenticated as CASHIER pinned to branchId
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("cashier-user", null,
                        List.of(new SimpleGrantedAuthority("ROLE_CASHIER")))
        );

        UUID unauthorizedBranchId = UUID.randomUUID();

        // Calling with unauthorizedBranchId should throw AccessDeniedException
        assertThatThrownBy(() -> tableService.getOverview(unauthorizedBranchId))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Access denied: You do not have permission to access data from another branch");

        assertThatThrownBy(() -> areaService.getAreas(unauthorizedBranchId))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessageContaining("Access denied: You do not have permission to access data from another branch");
    }

    @Test
    @DisplayName("Security: OWNER requires server-established target branch authority")
    void shouldRequireVerifiedBranchAuthority_WhenOwnerRequestsDifferentBranch() {
        // Authenticated as OWNER (tenant-level admin)
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken("owner-user", null,
                        List.of(new SimpleGrantedAuthority("ROLE_OWNER")))
        );

        UUID anotherBranchId = UUID.randomUUID();

        assertThatThrownBy(() -> tableService.getOverview(anotherBranchId)).isInstanceOf(AccessDeniedException.class);
        assertThatThrownBy(() -> areaService.getAreas(anotherBranchId)).isInstanceOf(AccessDeniedException.class);
        TenantContextHolder.setBranchId(anotherBranchId);
        // Positive after a server-established target branch scope, not the role alone.
        TableOverviewResponse overview = tableService.getOverview(anotherBranchId);
        assertThat(overview).isNotNull();
        assertThat(overview.branchId()).isEqualTo(anotherBranchId);

        List<AreaResponse> areas = areaService.getAreas(anotherBranchId);
        assertThat(areas).isNotNull();
    }
}
