package com.bf.recipe.edgecase;

import com.bf.recipe.client.CatalogIntegrationClient;
import com.bf.recipe.client.InventoryIntegrationClient;
import com.bf.recipe.client.dto.ProductDto;
import com.bf.recipe.client.dto.RawMaterialDto;
import com.bf.recipe.dto.RecipeItemRequest;
import com.bf.recipe.dto.SaveRecipeRequest;
import com.bf.recipe.exception.ResourceNotFoundException;
import com.bf.recipe.exception.ServiceUnavailableException;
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
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@DisplayName("Edge Cases & Exception Testing: Kiểm thử dữ liệu biên, lỗi validation và tương thích đơn vị đo lường")
class RecipeEdgeCasesTest {

    @Autowired
    private WebApplicationContext context;

    @MockitoBean
    private CatalogIntegrationClient catalogClient;

    @MockitoBean
    private InventoryIntegrationClient inventoryClient;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    private final UUID tenantId = UUID.randomUUID();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(SecurityMockMvcConfigurers.springSecurity())
                .build();
    }

    private void mockProduct(UUID id, String code, String name, BigDecimal price, String unit, String status) {
        ProductDto dto = new ProductDto(id, code, name, price, unit, status);
        when(catalogClient.getProductByIdOrThrow(eq(id))).thenReturn(dto);
        when(catalogClient.findProductById(eq(id))).thenReturn(Optional.of(dto));
    }

    private void mockRawMaterial(UUID id, String code, String name, String unit, BigDecimal stock, BigDecimal alert) {
        RawMaterialDto dto = new RawMaterialDto(id, code, name, unit, stock, alert);
        when(inventoryClient.getRawMaterialByIdOrThrow(eq(id))).thenReturn(dto);
        when(inventoryClient.findRawMaterialById(eq(id))).thenReturn(Optional.of(dto));
    }

    @Test
    @DisplayName("TC-Edge-01: Chặn HTTP 409 CONFLICT khi khai báo trùng nguyên liệu trong cùng mảng công thức")
    void shouldReturn409WhenDuplicateRawMaterialInPayload() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID duplicateMaterialId = UUID.randomUUID();

        mockProduct(productId, "P-DUP", "Món Trùng", new BigDecimal("35000"), "phần", "ACTIVE");

        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(duplicateMaterialId, new BigDecimal("50.0"), "g", null),
                new RecipeItemRequest(duplicateMaterialId, new BigDecimal("30.0"), "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(409))
                .andExpect(jsonPath("$.message").value("Nguyên liệu bị khai báo trùng lặp trong cùng một công thức (ID: " + duplicateMaterialId + ")."));
    }

    @Test
    @DisplayName("TC-Edge-02: Chặn HTTP 422 UNPROCESSABLE ENTITY khi đơn vị công thức khác nhóm đo lường với đơn vị kho (Mass vs Volume)")
    void shouldReturn422WhenUnitIsIncompatible() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        mockProduct(productId, "P-UOM", "Món Sai Đơn Vị", new BigDecimal("35000"), "ly", "ACTIVE");
        // Kho lưu theo Thể tích (lít), nhưng công thức khai báo theo Khối lượng (gram)
        mockRawMaterial(materialId, "RM-OIL", "Dầu Ăn", "l", new BigDecimal("10.0"), new BigDecimal("2.0"));

        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(materialId, new BigDecimal("100.0"), "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(422));
    }

    @Test
    @DisplayName("TC-Edge-03: Chặn HTTP 400 BAD REQUEST khi số lượng nguyên liệu bằng 0 hoặc số âm")
    void shouldReturn400WhenQuantityIsZeroOrNegative() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        SaveRecipeRequest zeroRequest = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(materialId, BigDecimal.ZERO, "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(zeroRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.errors['items[0].quantity']").exists());

        SaveRecipeRequest negativeRequest = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(materialId, new BigDecimal("-10.5"), "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(negativeRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value(400))
                .andExpect(jsonPath("$.errors['items[0].quantity']").exists());
    }

    @Test
    @DisplayName("TC-Edge-04: Chặn HTTP 400 BAD REQUEST khi đơn vị tính uom bị để trống")
    void shouldReturn400WhenUnitIsBlank() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        SaveRecipeRequest blankUnitRequest = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(materialId, new BigDecimal("10.0"), "   ", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(blankUnitRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors['items[0].unit']").exists());
    }

    @Test
    @DisplayName("TC-Edge-05: Chặn HTTP 400 BAD REQUEST khi mảng công thức rỗng (empty items)")
    void shouldReturn400WhenRecipeItemsListIsEmpty() throws Exception {
        UUID productId = UUID.randomUUID();

        SaveRecipeRequest emptyRequest = new SaveRecipeRequest(Collections.emptyList());

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(emptyRequest)))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.errors.items").exists());
    }

    @Test
    @DisplayName("TC-Edge-06: Chặn HTTP 404 NOT FOUND khi món ăn không tồn tại trong Catalog Service")
    void shouldReturn404WhenProductDoesNotExistInCatalog() throws Exception {
        UUID nonExistentProductId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        when(catalogClient.getProductByIdOrThrow(eq(nonExistentProductId)))
                .thenThrow(new ResourceNotFoundException("Món ăn không tồn tại trong hệ thống (ID: " + nonExistentProductId + ")"));

        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(materialId, new BigDecimal("10.0"), "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + nonExistentProductId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404))
                .andExpect(jsonPath("$.message").value("Món ăn không tồn tại trong hệ thống (ID: " + nonExistentProductId + ")"));
    }

    @Test
    @DisplayName("TC-Edge-07: Chuyển đổi HTTP 503 SERVICE UNAVAILABLE khi dịch vụ Catalog gặp sự cố kết nối hoặc timeout")
    void shouldReturn503WhenCatalogServiceFailsWithInfrastructureError() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        when(catalogClient.getProductByIdOrThrow(eq(productId)))
                .thenThrow(new ServiceUnavailableException("Catalog Service is down"));

        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(materialId, new BigDecimal("10.0"), "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(503))
                .andExpect(jsonPath("$.message").value("Catalog Service is down"));
    }

    @Test
    @DisplayName("TC-Edge-08: Xử lý định lượng số thập phân cực nhỏ (0.005g) và đảm bảo độ chính xác quy đổi")
    void shouldHandleHighPrecisionDecimalsCorrectly() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        mockProduct(productId, "M03", "Trà Cao Cấp", new BigDecimal("50000"), "ly", "ACTIVE");
        mockRawMaterial(materialId, "RM-SAFFRON", "Nhụy Hoa Nghệ Tây", "kg", new BigDecimal("1.0"), new BigDecimal("0.1"));

        // 0.005 gram saffron -> quy đổi sang kg: 0.005 * 0.001 = 0.000005 kg
        SaveRecipeRequest request = new SaveRecipeRequest(List.of(
                new RecipeItemRequest(materialId, new BigDecimal("0.005"), "g", null)
        ));

        mockMvc.perform(post("/api/v1/recipes/products/" + productId)
                        .with(jwt().jwt(jwt -> jwt.claim("tenant_id", tenantId.toString()))
                                .authorities(new SimpleGrantedAuthority("ROLE_OWNER")))
                        .header("X-Tenant-Id", tenantId.toString())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items[0].recipeQuantity").value(0.005))
                .andExpect(jsonPath("$.data.items[0].conversionFactor").value(1000.0));
    }
}
