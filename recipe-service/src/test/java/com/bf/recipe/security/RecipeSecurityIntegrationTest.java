package com.bf.recipe.security;

import com.bf.recipe.dto.RecipeDetailDto;
import com.bf.recipe.dto.SaveRecipeRequest;
import com.bf.recipe.dto.RecipeItemRequest;
import com.bf.recipe.service.RecipeService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@DisplayName("Security Integration Test: Spring Security Resource Server & RBAC")
class RecipeSecurityIntegrationTest {

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private RecipeService recipeService;

    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        if (objectMapper == null) {
            objectMapper = new ObjectMapper().findAndRegisterModules();
        }
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    @Test
    @DisplayName("Chặn HTTP 401 Unauthorized khi truy cập API bảo vệ mà không có JWT token")
    void shouldReturn401WhenNoAuthentication() throws Exception {
        UUID productId = UUID.randomUUID();

        mockMvc.perform(get("/api/v1/recipes/products/" + productId))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(401))
                .andExpect(jsonPath("$.message").value("Full authentication is required to access this resource"));
    }

    @Test
    @DisplayName("Chặn HTTP 403 Forbidden khi vai trò CASHIER cố tình tạo hoặc sửa công thức")
    void shouldReturn403WhenCashierAttemptsToSaveRecipe() throws Exception {
        UUID productId = UUID.randomUUID();
        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(UUID.randomUUID(), new BigDecimal("50.0"), "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_CASHIER")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403))
                .andExpect(jsonPath("$.message").value("Access denied: insufficient permissions to perform this operation"));
    }

    @Test
    @DisplayName("Cho phép HTTP 200 OK khi vai trò OWNER lưu công thức định lượng")
    void shouldAllowOwnerToSaveRecipe() throws Exception {
        UUID productId = UUID.randomUUID();
        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(UUID.randomUUID(), new BigDecimal("50.0"), "g", null)
        ));

        RecipeDetailDto mockDto = new RecipeDetailDto(
                productId, "TS01", "Trà sữa", "ly",
                Instant.now(), Collections.emptyList()
        );
        when(recipeService.saveOrUpdateRecipe(any())).thenReturn(mockDto);

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Thiết lập công thức định lượng thành công"));
    }

    @Test
    @DisplayName("Cho phép HTTP 200 OK khi vai trò STOREKEEPER lưu công thức định lượng")
    void shouldAllowStorekeeperToSaveRecipe() throws Exception {
        UUID productId = UUID.randomUUID();
        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(UUID.randomUUID(), new BigDecimal("50.0"), "g", null)
        ));

        RecipeDetailDto mockDto = new RecipeDetailDto(
                productId, "TS01", "Trà sữa", "ly",
                Instant.now(), Collections.emptyList()
        );
        when(recipeService.saveOrUpdateRecipe(any())).thenReturn(mockDto);

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_STOREKEEPER")))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("Chặn HTTP 403 Forbidden khi vai trò STOREKEEPER cố tình xóa toàn bộ công thức món")
    void shouldDenyStorekeeperToDeleteEntireRecipe() throws Exception {
        UUID productId = UUID.randomUUID();

        mockMvc.perform(delete("/api/v1/recipes/products/" + productId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_STOREKEEPER"))))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(403));
    }

    @Test
    @DisplayName("Cho phép HTTP 200 OK khi vai trò OWNER xóa toàn bộ công thức món")
    void shouldAllowOwnerToDeleteEntireRecipe() throws Exception {
        UUID productId = UUID.randomUUID();
        doNothing().when(recipeService).deleteRecipeBySellingProductId(productId);

        mockMvc.perform(delete("/api/v1/recipes/products/" + productId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_OWNER"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));
    }

    @Test
    @DisplayName("Cho phép HTTP 200 OK khi vai trò KITCHEN xem chi tiết công thức món")
    void shouldAllowKitchenToViewRecipeDetail() throws Exception {
        UUID productId = UUID.randomUUID();
        RecipeDetailDto mockDto = new RecipeDetailDto(
                productId, "TS01", "Trà sữa", "ly",
                Instant.now(), Collections.emptyList()
        );
        when(recipeService.getRecipeBySellingProductId(productId)).thenReturn(Optional.of(mockDto));

        mockMvc.perform(get("/api/v1/recipes/products/" + productId)
                        .with(jwt().authorities(new SimpleGrantedAuthority("ROLE_KITCHEN"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.productName").value("Trà sữa"));
    }

    @Test
    @DisplayName("Cho phép truy cập công khai không cần token vào OpenAPI Docs")
    void shouldAllowPublicAccessToSwaggerDocs() throws Exception {
        mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk());
    }
}
