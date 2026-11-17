package com.bf.catalog.controller;

import com.bf.catalog.dto.request.ProductStatusUpdateRequest;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.service.ProductService;
import com.bf.common.security.InternalAuthFilter;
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

import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Security Integration Test: Xác thực và phân quyền RBAC cho ProductController trong catalog-service")
class ProductSecurityIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private ProductService productService;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final UUID tenantId = UUID.randomUUID();
    private final UUID productId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    @Test
    @DisplayName("Chặn request chưa xác thực khi xóa món ăn -> HTTP 401 Unauthorized")
    void deleteProduct_Unauthenticated_Returns401() throws Exception {
        mockMvc.perform(delete("/api/v1/products/" + productId)
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("Unauthorized")));
    }

    @Test
    @DisplayName("Chặn request giả mạo header OWNER khi thiếu X-Internal-Secret hợp lệ -> HTTP 401 Unauthorized")
    void deleteProduct_SpoofedOwnerRole_WithoutSecret_Returns401() throws Exception {
        mockMvc.perform(delete("/api/v1/products/" + productId)
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "fake-secret")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("internal gateway secret")));
    }

    @Test
    @DisplayName("Chặn WAITER khi cố tình tạo món mới -> HTTP 403 Forbidden")
    void createProduct_WaiterRole_Returns403() throws Exception {
        String validPayload = """
                {
                    "categoryId": "%s",
                    "productCode": "SP-01",
                    "productName": "Trà Sữa",
                    "price": 30000,
                    "unit": "Ly"
                }
                """.formatted(UUID.randomUUID());

        mockMvc.perform(post("/api/v1/products")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "WAITER")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(validPayload))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("Access denied")));
    }

    @Test
    @DisplayName("Chặn WAITER khi cố tình cập nhật trạng thái món -> HTTP 403 Forbidden")
    void updateProductStatus_WaiterRole_Returns403() throws Exception {
        ProductStatusUpdateRequest request = new ProductStatusUpdateRequest(ProductStatus.OUT_OF_STOCK);

        mockMvc.perform(patch("/api/v1/products/" + productId + "/status")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "WAITER")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("Cho phép KITCHEN hoặc CASHIER cập nhật trạng thái món (báo hết món) -> HTTP 200 OK")
    void updateProductStatus_KitchenRole_Returns200() throws Exception {
        ProductStatusUpdateRequest request = new ProductStatusUpdateRequest(ProductStatus.OUT_OF_STOCK);

        mockMvc.perform(patch("/api/v1/products/" + productId + "/status")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "KITCHEN")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("Chặn MANAGER xóa món ăn (chỉ OWNER mới được xóa) -> HTTP 403 Forbidden")
    void deleteProduct_ManagerRole_Returns403() throws Exception {
        mockMvc.perform(delete("/api/v1/products/" + productId)
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "MANAGER")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false));
    }

    @Test
    @DisplayName("Cho phép OWNER xóa món ăn thành công -> HTTP 200 OK")
    void deleteProduct_OwnerRole_Returns200() throws Exception {
        mockMvc.perform(delete("/api/v1/products/" + productId)
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("US-12: Cho phép KITCHEN cập nhật trạng thái món theo chi nhánh -> HTTP 200 OK")
    void updateBranchAvailability_KitchenRole_Returns200() throws Exception {
        com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest request =
                new com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest(
                        UUID.randomUUID(), false, com.bf.catalog.entity.enums.UnavailableReason.OUT_OF_STOCK,
                        "Hết trứng", null, true
                );

        mockMvc.perform(patch("/api/v1/products/" + productId + "/branch-availability")
                        .header("X-Tenant-Id", tenantId.toString())
                        .header("X-Branch-Id", UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "KITCHEN")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("US-12: Chặn người dùng chưa xác thực cập nhật trạng thái món theo chi nhánh -> HTTP 401")
    void updateBranchAvailability_Unauthenticated_Returns401() throws Exception {
        com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest request =
                new com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest(
                        UUID.randomUUID(), false, com.bf.catalog.entity.enums.UnavailableReason.OUT_OF_STOCK,
                        "Hết trứng", null, true
                );

        mockMvc.perform(patch("/api/v1/products/" + productId + "/branch-availability")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnauthorized());
    }
}
