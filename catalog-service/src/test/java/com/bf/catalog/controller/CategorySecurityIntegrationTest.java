package com.bf.catalog.controller;

import com.bf.catalog.service.CategoryService;
import com.bf.common.security.InternalAuthFilter;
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
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@ActiveProfiles("test")
@DisplayName("Security Integration Test: Xác thực và phân quyền RBAC cho catalog-service qua common-library")
class CategorySecurityIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private CategoryService categoryService;

    private MockMvc mockMvc;
    private final UUID tenantId = UUID.randomUUID();
    private final UUID categoryId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    @Test
    @DisplayName("Chặn request chưa xác thực khi truy cập API danh mục -> HTTP 401 Unauthorized")
    void getCategories_Unauthenticated_Returns401() throws Exception {
        mockMvc.perform(get("/api/v1/categories")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("Unauthorized")));
    }

    @Test
    @DisplayName("Chặn request giả mạo header OWNER khi thiếu X-Internal-Secret hợp lệ -> HTTP 401 Unauthorized")
    void deleteCategory_SpoofedOwnerRole_WithoutSecret_Returns401() throws Exception {
        mockMvc.perform(delete("/api/v1/categories/" + categoryId)
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                        // Cố tình gửi thiếu hoặc gửi sai X-Internal-Secret
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "fake-secret")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("internal gateway secret")));
    }

    @Test
    @DisplayName("Chặn STAFF khi cố tình xóa danh mục yêu cầu quyền OWNER -> HTTP 403 Forbidden")
    void deleteCategory_StaffRole_Returns403() throws Exception {
        mockMvc.perform(delete("/api/v1/categories/" + categoryId)
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "STAFF")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.message").value(containsString("Access denied")));
    }

    @Test
    @DisplayName("Cho phép OWNER có Secret Gateway xóa danh mục thành công -> HTTP 200 OK")
    void deleteCategory_OwnerRole_Returns200() throws Exception {
        mockMvc.perform(delete("/api/v1/categories/" + categoryId)
                        .header("X-Tenant-Id", tenantId.toString())
                        .header(InternalAuthFilter.USER_ID_HEADER, UUID.randomUUID().toString())
                        .header(InternalAuthFilter.USER_ROLE_HEADER, "OWNER")
                        .header(InternalAuthFilter.INTERNAL_SECRET_HEADER, "bf-internal-secret-token-2026")
                        .contentType(MediaType.APPLICATION_JSON))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }
}
