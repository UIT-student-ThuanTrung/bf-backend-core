package com.bf.table.service;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.table.dto.request.CreateAreaRequest;
import com.bf.table.dto.request.CreateTableRequest;
import com.bf.table.dto.request.InternalTableSyncRequest;
import com.bf.table.dto.response.AreaResponse;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.dto.response.TableOverviewResponse;
import com.bf.table.entity.enums.TableStatus;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@ActiveProfiles("test")
class TableServiceIntegrationTest {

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
        assertThat(table1.status()).isEqualTo(TableStatus.AVAILABLE);
        assertThat(table1.tenantId()).isEqualTo(tenantId);
        assertThat(table1.branchId()).isEqualTo(branchId);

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

    @Test void lockedTableCopiesAndJsonRetainTenantAndBranch() throws Exception {
        var area = areaService.createArea(new CreateAreaRequest("LOCK-SCOPE", "Lock scope", 3), branchId);
        var table = tableService.createTable(new CreateTableRequest(area.id(), "LOCK-SCOPE", "Lock scope", 2, 0, 0), branchId);
        @SuppressWarnings("unchecked")
        var values = (org.springframework.data.redis.core.ValueOperations<String,String>) org.mockito.Mockito.mock(org.springframework.data.redis.core.ValueOperations.class);
        org.mockito.Mockito.when(stringRedisTemplate.opsForValue()).thenReturn(values);
        org.mockito.Mockito.when(values.get("table:lock:" + tenantId + ":" + branchId + ":" + table.id())).thenReturn("holder");
        var detail = tableService.getTableById(table.id(), branchId);
        var nested = areaService.getAreas(branchId).stream().filter(a -> a.id().equals(area.id())).findFirst().orElseThrow().tables().getFirst();
        for (var response : java.util.List.of(detail, nested)) {
            assertThat(response.isLocked()).isTrue();
            assertThat(response.tenantId()).isEqualTo(tenantId);
            assertThat(response.branchId()).isEqualTo(branchId);
            var mapper = tools.jackson.databind.json.JsonMapper.builder().findAndAddModules().build();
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
}
