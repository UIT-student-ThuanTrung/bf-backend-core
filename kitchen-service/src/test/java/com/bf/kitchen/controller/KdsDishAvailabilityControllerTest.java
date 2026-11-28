package com.bf.kitchen.controller;

import com.bf.kitchen.dto.request.MarkDishOutOfStockRequest;
import com.bf.common.multitenancy.TenantContextFilter;
import com.bf.kitchen.dto.response.DishAvailabilityResponse;
import com.bf.kitchen.dto.response.PrepAreaDishStatusResponse;
import com.bf.kitchen.service.KdsDishAvailabilityService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@DisplayName("KdsDishAvailabilityController Integration Test: US-12 KDS báo tạm hết món")
class KdsDishAvailabilityControllerTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private KdsDishAvailabilityService dishAvailabilityService;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final UUID tenantId = UUID.randomUUID();
    private final UUID branchId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();
    private final UUID prepAreaId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .addFilters(context.getBean(TenantContextFilter.class))
                .apply(springSecurity())
                .build();
    }

    @Test
    @DisplayName("US-12: POST /api/v1/kitchen/dishes/{productId}/out-of-stock success with ROLE_KITCHEN")
    void markDishOutOfStock_success() throws Exception {
        MarkDishOutOfStockRequest request = new MarkDishOutOfStockRequest(
                "OUT_OF_STOCK",
                "Hết trứng gà tươi",
                true,
                null
        );

        DishAvailabilityResponse response = DishAvailabilityResponse.builder()
                .productId(productId)
                .productName("Cà phê Trứng")
                .productCode("SP-CPTRUNG")
                .branchId(branchId)
                .isAvailable(false)
                .unavailableReason("OUT_OF_STOCK")
                .reasonDetail("Hết trứng gà tươi")
                .affectedDraftOrdersCount(2)
                .updatedAt(Instant.now())
                .build();

        when(dishAvailabilityService.markDishOutOfStock(eq(branchId), eq(productId), any(), any(), any()))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/kitchen/dishes/{productId}/out-of-stock", productId)
                        .with(user("barista_01").roles("KITCHEN"))
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.productId").value(productId.toString()))
                .andExpect(jsonPath("$.data.productName").value("Cà phê Trứng"))
                .andExpect(jsonPath("$.data.available").value(false))
                .andExpect(jsonPath("$.data.affectedDraftOrdersCount").value(2));
    }

    @Test
    @DisplayName("US-12: POST /api/v1/kitchen/dishes/{productId}/resume success with ROLE_KITCHEN")
    void resumeDish_success() throws Exception {
        DishAvailabilityResponse response = DishAvailabilityResponse.builder()
                .productId(productId)
                .productName("Cà phê Trứng")
                .branchId(branchId)
                .isAvailable(true)
                .updatedAt(Instant.now())
                .build();

        when(dishAvailabilityService.resumeDish(eq(branchId), eq(productId), any(), any()))
                .thenReturn(response);

        mockMvc.perform(post("/api/v1/kitchen/dishes/{productId}/resume", productId)
                        .with(user("barista_01").roles("KITCHEN"))
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.available").value(true));
    }

    @Test
    @DisplayName("US-12: GET /api/v1/kitchen/prep-areas/{prepAreaId}/dishes-status returns dishes availability")
    void getDishesStatusByPrepArea_success() throws Exception {
        PrepAreaDishStatusResponse item = PrepAreaDishStatusResponse.builder()
                .productId(productId)
                .productName("Cà phê Trứng")
                .prepAreaId(prepAreaId)
                .prepAreaName("Quầy Bar")
                .isAvailable(false)
                .unavailableReason("OUT_OF_STOCK")
                .build();

        when(dishAvailabilityService.getDishesStatusByPrepArea(branchId, prepAreaId))
                .thenReturn(List.of(item));

        mockMvc.perform(get("/api/v1/kitchen/prep-areas/{prepAreaId}/dishes-status", prepAreaId)
                        .with(user("barista_01").roles("KITCHEN"))
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data[0].productName").value("Cà phê Trứng"))
                .andExpect(jsonPath("$.data[0].available").value(false));
    }

    @Test
    @DisplayName("US-12: POST /api/v1/kitchen/dishes/{productId}/out-of-stock forbidden for unauthorized role")
    void markDishOutOfStock_forbidden_forUnauthorizedRole() throws Exception {
        MarkDishOutOfStockRequest request = new MarkDishOutOfStockRequest("OUT_OF_STOCK", null, true, null);

        mockMvc.perform(post("/api/v1/kitchen/dishes/{productId}/out-of-stock", productId)
                        .with(user("guest").roles("CUSTOMER"))
                        .header("X-Tenant-Id", tenantId)
                        .header("X-Branch-Id", branchId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden());
    }
}
