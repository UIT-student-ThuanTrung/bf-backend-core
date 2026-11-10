package com.bf.recipe.client;

import com.bf.common.multitenancy.TenantContextHolder;
import com.bf.recipe.client.config.TenantHeaderInterceptor;
import com.bf.recipe.client.dto.RawMaterialDto;
import com.bf.recipe.client.impl.InventoryRestClient;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.recipe.exception.ServiceUnavailableException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.math.BigDecimal;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

@DisplayName("Unit Test: InventoryRestClient - Tích hợp liên dịch vụ với inventory-service")
class InventoryRestClientTest {

    private MockRestServiceServer mockServer;
    private InventoryRestClient inventoryClient;
    private static final String BASE_URL = "http://inventory-service";

    @BeforeEach
    void setUp() {
        RestClient.Builder builder = RestClient.builder();
        builder.requestInterceptor(new TenantHeaderInterceptor());
        mockServer = MockRestServiceServer.bindTo(builder).build();
        TenantContextHolder.setTenantId(UUID.randomUUID());
        inventoryClient = new InventoryRestClient(builder, BASE_URL, "test-recipe-secret");
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("INVENTORY-01: Tra cứu nguyên liệu thành công (200 OK) và tự động đính kèm header X-Tenant-Id")
    void findRawMaterialById_ReturnsRawMaterial_WhenFound() {
        UUID tenantId = UUID.randomUUID();
        UUID materialId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);

        String jsonResponse = String.format("""
                {
                    "success": true, "code": 200, "data": { "ingredientId": "%s",
                    "ingredientCode": "MAT-TEA-OLONG",
                    "name": "Cốt Trà Ô Long",
                    "baseUnit": "kg",
                    "isActive": true,
                    "minStock": 5.0 }
                }
                """, materialId);

        mockServer.expect(requestTo(BASE_URL + "/api/v1/ingredients/" + materialId))
                .andExpect(method(HttpMethod.GET))
                .andExpect(header("X-Tenant-Id", tenantId.toString()))
                .andRespond(withSuccess(jsonResponse, MediaType.APPLICATION_JSON));

        Optional<RawMaterialDto> resultOpt = inventoryClient.findRawMaterialById(materialId);

        assertThat(resultOpt).isPresent();
        RawMaterialDto material = resultOpt.get();
        assertThat(material.id()).isEqualTo(materialId);
        assertThat(material.materialCode()).isEqualTo("MAT-TEA-OLONG");
        assertThat(material.materialName()).isEqualTo("Cốt Trà Ô Long");
        assertThat(material.unit()).isEqualTo("kg");
        assertThat(material.stockQuantity()).isNull();
        assertThat(material.minStockAlert()).isEqualByComparingTo(new BigDecimal("5.0"));

        mockServer.verify();
    }

    @Test
    @DisplayName("INVENTORY-02: Trả về Optional.empty() khi nguyên liệu không tồn tại (404 Not Found)")
    void findRawMaterialById_ReturnsEmpty_WhenNotFound() {
        UUID materialId = UUID.randomUUID();

        mockServer.expect(requestTo(BASE_URL + "/api/v1/ingredients/" + materialId))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        Optional<RawMaterialDto> result = inventoryClient.findRawMaterialById(materialId);

        assertThat(result).isEmpty();
        mockServer.verify();
    }

    @Test
    @DisplayName("INVENTORY-03: getRawMaterialByIdOrThrow ném ResourceNotFoundException khi 404")
    void getRawMaterialByIdOrThrow_ThrowsResourceNotFoundException_WhenNotFound() {
        UUID materialId = UUID.randomUUID();

        mockServer.expect(requestTo(BASE_URL + "/api/v1/ingredients/" + materialId))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.NOT_FOUND));

        assertThatThrownBy(() -> inventoryClient.getRawMaterialByIdOrThrow(materialId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Nguyên liệu thô không tồn tại trong kho");

        mockServer.verify();
    }

    @Test
    @DisplayName("INVENTORY-04: Ném ServiceUnavailableException khi inventory-service trả về lỗi 500")
    void findRawMaterialById_ThrowsServiceUnavailableException_WhenServerError() {
        UUID materialId = UUID.randomUUID();

        mockServer.expect(requestTo(BASE_URL + "/api/v1/ingredients/" + materialId))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.INTERNAL_SERVER_ERROR));

        assertThatThrownBy(() -> inventoryClient.findRawMaterialById(materialId))
                .isInstanceOf(ServiceUnavailableException.class)
                .hasMessageContaining("Inventory Service");

        mockServer.verify();
    }

    @Test
    @DisplayName("INVENTORY-05: Trả về Optional.empty() ngay lập tức nếu rawMaterialId là null")
    void findRawMaterialById_ReturnsEmpty_WhenMaterialIdIsNull() {
        Optional<RawMaterialDto> result = inventoryClient.findRawMaterialById(null);
        assertThat(result).isEmpty();
    }
    @Test
    void forbiddenIsNotTreatedAsMissingIngredient() {
        UUID id = UUID.randomUUID();
        mockServer.expect(requestTo(BASE_URL + "/api/v1/ingredients/" + id))
                .andExpect(header("X-Internal-Secret", "test-recipe-secret"))
                .andRespond(withStatus(HttpStatus.FORBIDDEN));
        assertThatThrownBy(() -> inventoryClient.findRawMaterialById(id))
                .isInstanceOf(ServiceUnavailableException.class);
        mockServer.verify();
    }
    @Test
    void missingTenantFailsBeforeNetworkCall() {
        TenantContextHolder.clear();
        assertThatThrownBy(() -> inventoryClient.findRawMaterialById(UUID.randomUUID()))
                .isInstanceOf(ServiceUnavailableException.class);
        mockServer.verify();
    }
    @Test
    void malformedSuccessEnvelopeIsRejected() {
        UUID id = UUID.randomUUID();
        mockServer.expect(requestTo(BASE_URL + "/api/v1/ingredients/" + id))
                .andRespond(withSuccess("{\"success\":true,\"code\":200,\"data\":null}", MediaType.APPLICATION_JSON));
        assertThatThrownBy(() -> inventoryClient.findRawMaterialById(id))
                .isInstanceOf(ServiceUnavailableException.class);
        mockServer.verify();
    }
}

