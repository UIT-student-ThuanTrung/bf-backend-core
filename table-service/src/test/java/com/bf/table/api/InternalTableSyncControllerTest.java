package com.bf.table.api;

import com.bf.table.internal.controller.InternalTableSyncController;
import com.bf.table.internal.controller.InternalTableSyncController.VerifyTableRequest;
import com.bf.table.service.TableService;
import com.bf.table.service.TableService.DurableAck;
import com.bf.table.service.TableService.TableAuthority;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.time.Instant;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class InternalTableSyncControllerTest {

    private final String secret = "test-internal-secret";
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID tableId = UUID.randomUUID();

    @Test
    void verifyTableSuccessWhenAuthorized() throws Exception {
        var tableService = mock(TableService.class);
        var controller = new InternalTableSyncController(tableService);
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        when(tableService.verifyTable(tableId, tenantId, branchId))
                .thenReturn(new TableAuthority(tableId, tenantId, branchId, true, "AVAILABLE"));

        mvc.perform(post("/internal/v1/tables/verify-table")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content("{\"tableId\":\"" + tableId + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.status").value("AVAILABLE"));

        verify(tableService).verifyTable(tableId, tenantId, branchId);
    }

    @Test
    void receiveTableEventSuccess() throws Exception {
        var tableService = mock(TableService.class);
        var controller = new InternalTableSyncController(tableService);
        ReflectionTestUtils.setField(controller, "orderSecret", secret);
        var mvc = MockMvcBuilders.standaloneSetup(controller).build();

        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        when(tableService.receiveTableEvent(any(), eq(tenantId), eq(branchId)))
                .thenReturn(new DurableAck(eventId, true));

        String body = String.format(
                "{\"eventId\":\"%s\",\"tableId\":\"%s\",\"orderId\":\"%s\",\"claimEpoch\":1,\"orderVersion\":1,\"status\":\"OCCUPIED\",\"occurredAt\":\"%s\"}",
                eventId, tableId, orderId, Instant.now()
        );

        mvc.perform(post("/internal/v1/tables/receive")
                        .header("X-Internal-Secret", secret)
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType("application/json")
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.eventId").value(eventId.toString()))
                .andExpect(jsonPath("$.data.durable").value(true));

        verify(tableService).receiveTableEvent(any(), eq(tenantId), eq(branchId));
    }
}
