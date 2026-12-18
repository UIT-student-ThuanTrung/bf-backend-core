package com.bf.recipe.integration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.recipe.client.CatalogIntegrationClient;
import com.bf.recipe.client.InventoryIntegrationClient;
import com.bf.recipe.client.dto.ProductDto;
import com.bf.recipe.client.dto.RawMaterialDto;
import com.bf.recipe.dto.RecipeItemRequest;
import com.bf.recipe.dto.SaveRecipeRequest;
import com.bf.recipe.exception.ServiceUnavailableException;
import com.bf.recipe.repository.ProductRecipeRepository;
import com.bf.recipe.security.AccessVerificationClient;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

@SpringBootTest
@DisplayName(
        "E2E Integration Test: Toàn trình vòng đời BOM Recipe, Giao dịch nguyên tử & Cô lập đa"
            + " khách thuê")
@Import(RecipeEndToEndIntegrationTest.SignedFixtureConfig.class)
class RecipeEndToEndIntegrationTest {
    private static final RSAKey FIXTURE_KEY = fixtureKey();
    private final Set<String> admissions = ConcurrentHashMap.newKeySet();
    @MockitoBean AccessVerificationClient accessAuthority;

    private static RSAKey fixtureKey() {
        try {
            return new RSAKeyGenerator(2048).generate();
        } catch (Exception failure) {
            throw new IllegalStateException("Synthetic fixture key failed", failure);
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SignedFixtureConfig {
        @Bean
        @Primary
        JwtDecoder signedFixtureDecoder() throws Exception {
            return NimbusJwtDecoder.withPublicKey(FIXTURE_KEY.toRSAPublicKey()).build();
        }
    }

    private void configureAuthority() {
        // A single request-bound registration authorizes only this fixture request.
        // Unknown tokens, contexts and replays are denied. Actual PostgreSQL is a separate gate.
        doAnswer(
                        call -> {
                            String token = call.getArgument(0),
                                    method = call.getArgument(1),
                                    path = call.getArgument(2);
                            if (!admissions.remove(token + "\n" + method + "\n" + path)) {
                                throw new AccessVerificationClient.Denied(401);
                            }
                            return System.nanoTime() + 1_000_000_000L;
                        })
                .when(accessAuthority)
                .verifyUntil(anyString(), anyString(), anyString());
    }

    private RequestPostProcessor signed(UUID scopedTenant, String role) {
        return request -> {
            try {
                Instant now = Instant.now();
                var claims =
                        new JWTClaimsSet.Builder()
                                .issuer("bf-auth-service")
                                .subject(UUID.randomUUID().toString())
                                .jwtID(UUID.randomUUID().toString())
                                .issueTime(Date.from(now))
                                .expirationTime(Date.from(now.plusSeconds(300)))
                                .claim("access_version", 1L)
                                .claim("security_revision", 0L)
                                .claim("tenant_revision", 0L)
                                .claim("access_profile", "STAFF")
                                .claim("tenant_id", scopedTenant.toString())
                                .claim("role", role);
                var token = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims.build());
                token.sign(new RSASSASigner(FIXTURE_KEY));
                String bearer = token.serialize();
                admissions.add(
                        bearer + "\n" + request.getMethod() + "\n" + request.getRequestURI());
                request.addHeader("Authorization", "Bearer " + bearer);
                return request;
            } catch (Exception failure) {
                throw new IllegalStateException("Cannot sign synthetic fixture", failure);
            }
        };
    }

    @Test
    void headerOnlyHumanRecipeAdmissionIsDenied() throws Exception {
        mockMvc.perform(
                        get("/api/v1/recipes/products/" + UUID.randomUUID())
                                .header("X-Tenant-Id", UUID.randomUUID().toString())
                                .header("X-User-Role", "OWNER"))
                .andExpect(status().isUnauthorized());
    }

    @Autowired private WebApplicationContext context;

    @Autowired private ProductRecipeRepository recipeRepository;

    @MockitoBean private CatalogIntegrationClient catalogClient;

    @MockitoBean private InventoryIntegrationClient inventoryClient;

    private MockMvc mockMvc;
    private final ObjectMapper objectMapper = new ObjectMapper().findAndRegisterModules();

    @BeforeEach
    void setUp() {
        configureAuthority();
        mockMvc =
                MockMvcBuilders.webAppContextSetup(context)
                        .apply(SecurityMockMvcConfigurers.springSecurity())
                        .build();
    }

    private void mockProduct(
            UUID id, String code, String name, BigDecimal price, String unit, String status) {
        ProductDto dto = new ProductDto(id, code, name, price, unit, status);
        when(catalogClient.getProductByIdOrThrow(eq(id))).thenReturn(dto);
        when(catalogClient.findProductById(eq(id))).thenReturn(Optional.of(dto));
    }

    private void mockRawMaterial(
            UUID id, String code, String name, String unit, BigDecimal stock, BigDecimal alert) {
        RawMaterialDto dto = new RawMaterialDto(id, code, name, unit, stock, alert);
        when(inventoryClient.getRawMaterialByIdOrThrow(eq(id))).thenReturn(dto);
        when(inventoryClient.findRawMaterialById(eq(id))).thenReturn(Optional.of(dto));
    }

    @Test
    @DisplayName(
            "TC-01: Vòng đời toàn trình công thức món: Tạo -> Xem chi tiết -> Tính trừ kho -> Xóa 1"
                + " nguyên liệu -> Xóa toàn bộ")
    void shouldExecuteFullRecipeLifecycle() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID teaId = UUID.randomUUID();
        UUID milkId = UUID.randomUUID();

        // 1. Mock Catalog & Inventory
        mockProduct(
                productId, "TS-01", "Trà Sữa Trân Châu", new BigDecimal("30000"), "ly", "ACTIVE");
        mockRawMaterial(
                teaId,
                "RM-01",
                "Cốt Trà Đen",
                "kg",
                new BigDecimal("100.0"),
                new BigDecimal("5.0"));
        mockRawMaterial(
                milkId,
                "RM-02",
                "Sữa Tươi Tiệt Trùng",
                "l",
                new BigDecimal("50.0"),
                new BigDecimal("5.0"));

        // 2. Tạo công thức mới (30g Cốt Trà + 150ml Sữa Tươi)
        SaveRecipeRequest saveRequest =
                new SaveRecipeRequest(
                        List.of(
                                new RecipeItemRequest(teaId, new BigDecimal("30.0"), "g", null),
                                new RecipeItemRequest(
                                        milkId, new BigDecimal("150.0"), "ml", null)));

        mockMvc.perform(
                        post("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantId, "OWNER"))
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(saveRequest)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.sellingProductId").value(productId.toString()))
                .andExpect(jsonPath("$.data.items.length()").value(2));

        // 3. Xem chi tiết công thức món ăn vừa tạo
        mockMvc.perform(
                        get("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantId, "KITCHEN"))
                                .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.productName").value("Trà Sữa Trân Châu"))
                .andExpect(jsonPath("$.data.items[0].conversionFactor").value(1000.0))
                .andExpect(jsonPath("$.data.items[1].conversionFactor").value(1000.0));

        // 4. Tính toán tiêu hao nguyên liệu trừ kho cho 2 ly trà sữa
        mockMvc.perform(
                        get("/api/v1/recipes/products/" + productId + "/deductions")
                                .param("quantity", "2.0")
                                .with(signed(tenantId, "CASHIER"))
                                .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.length()").value(2))
                // 2 ly * 30g * 0.001 = 0.060 kg trà
                // 2 ly * 150ml * 0.001 = 0.300 l sữa
                .andExpect(
                        jsonPath(
                                        "$.data[?(@.rawMaterialId == '"
                                                + teaId
                                                + "')].totalStockDeduction")
                                .value(0.060))
                .andExpect(
                        jsonPath(
                                        "$.data[?(@.rawMaterialId == '"
                                                + milkId
                                                + "')].totalStockDeduction")
                                .value(0.300));

        // 5. Xóa 1 nguyên liệu khỏi công thức (xóa Cốt Trà)
        mockMvc.perform(
                        delete("/api/v1/recipes/products/" + productId + "/materials/" + teaId)
                                .with(signed(tenantId, "STOREKEEPER"))
                                .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.message").value("Đã xóa nguyên liệu khỏi công thức"));

        // 6. Kiểm tra lại chỉ còn 1 nguyên liệu (Sữa Tươi)
        mockMvc.perform(
                        get("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantId, "STOREKEEPER"))
                                .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].rawMaterialId").value(milkId.toString()));

        // 7. Xóa toàn bộ công thức của món
        mockMvc.perform(
                        delete("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantId, "OWNER"))
                                .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        // 8. Tra cứu lại sau khi xóa toàn bộ -> Phải trả về 404 NOT_FOUND
        mockMvc.perform(
                        get("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantId, "OWNER"))
                                .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));
    }

    @Test
    @DisplayName(
            "TC-02: Tính nguyên tử (Atomicity): Rollback giao dịch nếu tra cứu nguyên liệu thất"
                + " bại, bảo toàn công thức cũ")
    void shouldRollbackTransactionAndPreserveOldRecipeWhenDownstreamFails() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID mat1 = UUID.randomUUID();
        UUID mat2 = UUID.randomUUID();

        mockProduct(productId, "CF-01", "Cà Phê Sữa", new BigDecimal("25000"), "ly", "ACTIVE");
        mockRawMaterial(
                mat1, "RM-CF", "Cà Phê Hạt", "kg", new BigDecimal("50.0"), new BigDecimal("5.0"));

        // 1. Lưu công thức ban đầu với 1 nguyên liệu
        SaveRecipeRequest initialRequest =
                new SaveRecipeRequest(
                        List.of(new RecipeItemRequest(mat1, new BigDecimal("20.0"), "g", null)));

        mockMvc.perform(
                        post("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantId, "OWNER"))
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(initialRequest)))
                .andExpect(status().isOk());

        // 2. Thử cập nhật công thức mới với 2 nguyên liệu, nhưng nguyên liệu thứ 2 bị lỗi
        // downstream ServiceUnavailable
        when(inventoryClient.getRawMaterialByIdOrThrow(eq(mat2)))
                .thenThrow(new ServiceUnavailableException("Inventory service connection timeout"));
        when(inventoryClient.findRawMaterialById(eq(mat2)))
                .thenThrow(new ServiceUnavailableException("Inventory service connection timeout"));

        SaveRecipeRequest failingRequest =
                new SaveRecipeRequest(
                        List.of(
                                new RecipeItemRequest(mat1, new BigDecimal("25.0"), "g", null),
                                new RecipeItemRequest(mat2, new BigDecimal("40.0"), "ml", null)));

        mockMvc.perform(
                        post("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantId, "OWNER"))
                                .header("X-Tenant-Id", tenantId.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(failingRequest)))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value(503));

        // 3. Kiểm tra công thức cũ vẫn còn nguyên vẹn trong DB
        mockMvc.perform(
                        get("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantId, "OWNER"))
                                .header("X-Tenant-Id", tenantId.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1))
                .andExpect(jsonPath("$.data.items[0].rawMaterialId").value(mat1.toString()))
                .andExpect(jsonPath("$.data.items[0].recipeQuantity").value(20.0));
    }

    @Test
    @DisplayName(
            "TC-03: Cô lập dữ liệu đa khách thuê: Tenant B không thể thấy hoặc tác động đến công"
                + " thức của Tenant A")
    void shouldIsolateRecipeDataBetweenTenants() throws Exception {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();
        UUID productId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();

        mockProduct(productId, "M01", "Bánh Mì", new BigDecimal("20000"), "cái", "ACTIVE");
        mockRawMaterial(
                materialId,
                "RM-B01",
                "Bột Mì",
                "kg",
                new BigDecimal("10.0"),
                new BigDecimal("2.0"));

        // Tenant A tạo công thức
        SaveRecipeRequest request =
                new SaveRecipeRequest(
                        List.of(
                                new RecipeItemRequest(
                                        materialId, new BigDecimal("100.0"), "g", null)));

        mockMvc.perform(
                        post("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantA, "OWNER"))
                                .header("X-Tenant-Id", tenantA.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk());

        String scopedPath = "/api/v1/recipes/products/" + productId;
        mockMvc.perform(get(scopedPath + "/deductions").with(signed(tenantB, "OWNER"))
                        .header("X-Tenant-Id", tenantB.toString()))
                .andExpect(status().isNotFound());

        // Tenant B cố gắng đọc công thức của món đó -> Trả về 404 NOT_FOUND
        mockMvc.perform(
                        get("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantB, "OWNER"))
                                .header("X-Tenant-Id", tenantB.toString()))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value(404));

        mockMvc.perform(
                        delete("/api/v1/recipes/products/" + productId + "/materials/" + materialId)
                                .with(signed(tenantB, "OWNER"))
                                .header("X-Tenant-Id", tenantB.toString()))
                .andExpect(status().isForbidden());

        mockMvc.perform(
                        delete("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantB, "OWNER"))
                                .header("X-Tenant-Id", tenantB.toString()))
                .andExpect(status().isForbidden());

        // Tenant A kiểm tra lại -> Công thức của Tenant A vẫn còn nguyên vẹn!
        mockMvc.perform(
                        get("/api/v1/recipes/products/" + productId)
                                .with(signed(tenantA, "OWNER"))
                                .header("X-Tenant-Id", tenantA.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.items.length()").value(1));
        // Catalog only resolves this product under A. The scoped lookup has its own PostgreSQL test.
        when(catalogClient.getProductByIdOrThrow(eq(productId))).thenAnswer(call -> {
            assertThat(TenantContextHolder.getTenantId()).isEqualTo(tenantB);
            throw new ResourceNotFoundException("Product not visible");
        });
        for (var action : List.of(post(scopedPath), put(scopedPath))) {
            mockMvc.perform(action.with(signed(tenantB, "OWNER"))
                            .header("X-Tenant-Id", tenantB.toString())
                            .contentType(MediaType.APPLICATION_JSON)
                            .content(objectMapper.writeValueAsString(request)))
                    .andExpect(status().isNotFound());
        }
        mockMvc.perform(get(scopedPath + "/deductions").with(signed(tenantA, "OWNER"))
                        .header("X-Tenant-Id", tenantA.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data[0].totalStockDeduction").value(0.1));
    }

    @Test
    @DisplayName(
            "TC-04: Concurrency & Thread-Safety: Đảm bảo TenantContextHolder không bị xung đột khi"
                + " nhiều request chạy đồng thời")
    void shouldMaintainTenantIsolationUnderConcurrentRequests() throws Exception {
        UUID tenant1 = UUID.randomUUID();
        UUID tenant2 = UUID.randomUUID();
        UUID product1 = UUID.randomUUID();
        UUID product2 = UUID.randomUUID();
        UUID mat = UUID.randomUUID();

        mockProduct(product1, "P1", "Product 1", new BigDecimal("20000"), "ly", "ACTIVE");
        mockProduct(product2, "P2", "Product 2", new BigDecimal("20000"), "ly", "ACTIVE");
        mockRawMaterial(
                mat, "M1", "Material 1", "kg", new BigDecimal("10.0"), new BigDecimal("1.0"));

        // Lưu công thức cho từng tenant
        SaveRecipeRequest r1 =
                new SaveRecipeRequest(
                        List.of(new RecipeItemRequest(mat, new BigDecimal("10.0"), "g", null)));
        SaveRecipeRequest r2 =
                new SaveRecipeRequest(
                        List.of(new RecipeItemRequest(mat, new BigDecimal("20.0"), "g", null)));

        mockMvc.perform(
                        post("/api/v1/recipes/products/" + product1)
                                .with(signed(tenant1, "OWNER"))
                                .header("X-Tenant-Id", tenant1.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(r1)))
                .andExpect(status().isOk());

        mockMvc.perform(
                        post("/api/v1/recipes/products/" + product2)
                                .with(signed(tenant2, "OWNER"))
                                .header("X-Tenant-Id", tenant2.toString())
                                .contentType(MediaType.APPLICATION_JSON)
                                .content(objectMapper.writeValueAsString(r2)))
                .andExpect(status().isOk());

        // Chạy 10 threads đồng thời truy vấn
        ExecutorService executor = Executors.newFixedThreadPool(4);
        List<Callable<Boolean>> tasks = new ArrayList<>();

        for (int i = 0; i < 10; i++) {
            boolean isTenant1 = (i % 2 == 0);
            UUID currentTenant = isTenant1 ? tenant1 : tenant2;
            UUID currentProduct = isTenant1 ? product1 : product2;
            BigDecimal expectedAmount = isTenant1 ? new BigDecimal("10.0") : new BigDecimal("20.0");

            tasks.add(
                    () -> {
                        MvcResult result =
                                mockMvc.perform(
                                                get("/api/v1/recipes/products/" + currentProduct)
                                                        .with(signed(currentTenant, "KITCHEN"))
                                                        .header(
                                                                "X-Tenant-Id",
                                                                currentTenant.toString()))
                                        .andExpect(status().isOk())
                                        .andReturn();

                        JsonNode root =
                                objectMapper.readTree(result.getResponse().getContentAsString());
                        double amount =
                                root.get("data")
                                        .get("items")
                                        .get(0)
                                        .get("recipeQuantity")
                                        .asDouble();
                        return Math.abs(amount - expectedAmount.doubleValue()) < 0.001;
                    });
        }

        List<Future<Boolean>> futures = executor.invokeAll(tasks);
        for (Future<Boolean> future : futures) {
            assertThat(future.get()).isTrue();
        }
        executor.shutdown();
    }
}
