package com.bf.recipe.controller;

import com.bf.recipe.dto.MaterialDeductionDto;
import com.bf.recipe.dto.RecipeDetailDto;
import com.bf.recipe.dto.RecipeItemDetailDto;
import com.bf.recipe.exception.DuplicateRecipeItemException;
import com.bf.recipe.exception.GlobalExceptionHandler;
import com.bf.recipe.exception.ResourceNotFoundException;
import com.bf.recipe.exception.ServiceUnavailableException;
import com.bf.recipe.service.RecipeService;
import com.bf.recipe.uom.exception.IncompatibleUnitException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@ExtendWith(MockitoExtension.class)
@DisplayName("WebMvc Test: RecipeController - Kiểm thử các REST API endpoints của recipe-service")
class RecipeControllerTest {

    private MockMvc mockMvc;
    private ObjectMapper objectMapper;

    @Mock
    private RecipeService recipeService;

    @InjectMocks
    private RecipeController recipeController;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        objectMapper.findAndRegisterModules();
        mockMvc = MockMvcBuilders.standaloneSetup(recipeController)
                .setControllerAdvice(new GlobalExceptionHandler())
                .build();
    }

    @Test
    @DisplayName("API-01: POST /products/{id} - Thiết lập công thức thành công trả về 200 OK")
    void saveRecipe_Returns200_WhenValidPayload() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        String requestJson = String.format("""
                {
                    "items": [
                        {
                            "rawMaterialId": "%s",
                            "quantity": 30.0,
                            "unit": "g"
                        }
                    ]
                }
                """, matId);

        RecipeItemDetailDto itemDetail = new RecipeItemDetailDto(
                matId, "MAT-TEA", "Cốt Trà", new BigDecimal("30.000"), "g", "kg", new BigDecimal("1000.0000"), new BigDecimal("0.030")
        );
        RecipeDetailDto detailDto = new RecipeDetailDto(
                productId, "TS-01", "Trà Sữa Ô Long", "Ly", Instant.now(), List.of(itemDetail)
        );

        when(recipeService.saveOrUpdateRecipe(any())).thenReturn(detailDto);

        mockMvc.perform(post("/api/v1/recipes/products/{productId}", productId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.code", is(200)))
                .andExpect(jsonPath("$.data.sellingProductId", is(productId.toString())))
                .andExpect(jsonPath("$.data.productName", is("Trà Sữa Ô Long")))
                .andExpect(jsonPath("$.data.items", hasSize(1)))
                .andExpect(jsonPath("$.data.items[0].rawMaterialName", is("Cốt Trà")));
    }

    @Test
    @DisplayName("API-02: POST /products/{id} - Trả về 400 Bad Request khi payload vi phạm Bean Validation")
    void saveRecipe_Returns400_WhenValidationFails() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        // quantity <= 0 và unit bị rỗng
        String invalidJson = String.format("""
                {
                    "items": [
                        {
                            "rawMaterialId": "%s",
                            "quantity": -5.0,
                            "unit": ""
                        }
                    ]
                }
                """, matId);

        mockMvc.perform(post("/api/v1/recipes/products/{productId}", productId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(invalidJson))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success", is(false)))
                .andExpect(jsonPath("$.code", is(400)))
                .andExpect(jsonPath("$.errors['items[0].quantity']", containsString("lớn hơn 0")))
                .andExpect(jsonPath("$.errors['items[0].unit']", containsString("không được để trống")));
    }

    @Test
    @DisplayName("API-03: POST /products/{id} - Trả về 409 Conflict khi nguyên liệu bị trùng lặp")
    void saveRecipe_Returns409_WhenDuplicateItems() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        String requestJson = String.format("""
                {
                    "items": [
                        { "rawMaterialId": "%s", "quantity": 10.0, "unit": "g" },
                        { "rawMaterialId": "%s", "quantity": 20.0, "unit": "g" }
                    ]
                }
                """, matId, matId);

        when(recipeService.saveOrUpdateRecipe(any()))
                .thenThrow(new DuplicateRecipeItemException("Nguyên liệu bị khai báo trùng lặp"));

        mockMvc.perform(post("/api/v1/recipes/products/{productId}", productId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.success", is(false)))
                .andExpect(jsonPath("$.code", is(409)))
                .andExpect(jsonPath("$.message", containsString("trùng lặp")));
    }

    @Test
    @DisplayName("API-04: POST /products/{id} - Trả về 422 Unprocessable Entity khi đơn vị không tương thích")
    void saveRecipe_Returns422_WhenIncompatibleUnits() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        String requestJson = String.format("""
                {
                    "items": [
                        { "rawMaterialId": "%s", "quantity": 10.0, "unit": "ml" }
                    ]
                }
                """, matId);

        when(recipeService.saveOrUpdateRecipe(any()))
                .thenThrow(new IncompatibleUnitException("Không thể quy đổi giữa kg và ml"));

        mockMvc.perform(post("/api/v1/recipes/products/{productId}", productId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.success", is(false)))
                .andExpect(jsonPath("$.code", is(422)))
                .andExpect(jsonPath("$.message", containsString("Không thể quy đổi")));
    }

    @Test
    @DisplayName("API-05: POST /products/{id} - Trả về 404 Not Found khi món hoặc nguyên liệu không tồn tại")
    void saveRecipe_Returns404_WhenResourceNotFound() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        String requestJson = String.format("""
                {
                    "items": [
                        { "rawMaterialId": "%s", "quantity": 10.0, "unit": "g" }
                    ]
                }
                """, matId);

        when(recipeService.saveOrUpdateRecipe(any()))
                .thenThrow(new ResourceNotFoundException("Món bán không tồn tại trong thực đơn"));

        mockMvc.perform(post("/api/v1/recipes/products/{productId}", productId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success", is(false)))
                .andExpect(jsonPath("$.code", is(404)))
                .andExpect(jsonPath("$.message", containsString("không tồn tại")));
    }

    @Test
    @DisplayName("API-06: POST /products/{id} - Trả về 503 Service Unavailable khi upstream sập")
    void saveRecipe_Returns503_WhenServiceUnavailable() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        String requestJson = String.format("""
                {
                    "items": [
                        { "rawMaterialId": "%s", "quantity": 10.0, "unit": "g" }
                    ]
                }
                """, matId);

        when(recipeService.saveOrUpdateRecipe(any()))
                .thenThrow(new ServiceUnavailableException("Dịch vụ Catalog hiện không khả dụng"));

        mockMvc.perform(post("/api/v1/recipes/products/{productId}", productId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(requestJson))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.success", is(false)))
                .andExpect(jsonPath("$.code", is(503)))
                .andExpect(jsonPath("$.message", containsString("không khả dụng")));
    }

    @Test
    @DisplayName("API-07: GET /products/{id} - Trả về 200 OK khi tìm thấy công thức")
    void getRecipeByProductId_Returns200_WhenFound() throws Exception {
        UUID productId = UUID.randomUUID();
        RecipeDetailDto detailDto = new RecipeDetailDto(
                productId, "TS-01", "Trà Sữa Ô Long", "Ly", Instant.now(), List.of()
        );

        when(recipeService.getRecipeBySellingProductId(productId)).thenReturn(Optional.of(detailDto));

        mockMvc.perform(get("/api/v1/recipes/products/{productId}", productId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data.productName", is("Trà Sữa Ô Long")));
    }

    @Test
    @DisplayName("API-08: GET /products/{id} - Trả về 404 Not Found khi món chưa có công thức")
    void getRecipeByProductId_Returns404_WhenNotFound() throws Exception {
        UUID productId = UUID.randomUUID();

        when(recipeService.getRecipeBySellingProductId(productId)).thenReturn(Optional.empty());

        mockMvc.perform(get("/api/v1/recipes/products/{productId}", productId))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.success", is(false)))
                .andExpect(jsonPath("$.code", is(404)))
                .andExpect(jsonPath("$.message", containsString("chưa có công thức")));
    }

    @Test
    @DisplayName("API-09: DELETE /products/{id} - Xóa công thức trả về 200 OK")
    void deleteRecipe_Returns200() throws Exception {
        UUID productId = UUID.randomUUID();
        doNothing().when(recipeService).deleteRecipeBySellingProductId(productId);

        mockMvc.perform(delete("/api/v1/recipes/products/{productId}", productId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.message", containsString("Đã xóa toàn bộ")));
    }

    @Test
    @DisplayName("API-10: DELETE /products/{id}/materials/{matId} - Xóa nguyên liệu lẻ trả về 200 OK")
    void deleteRecipeItem_Returns200() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();
        doNothing().when(recipeService).deleteRecipeItem(productId, matId);

        mockMvc.perform(delete("/api/v1/recipes/products/{productId}/materials/{rawMaterialId}", productId, matId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.message", containsString("Đã xóa nguyên liệu")));
    }

    @Test
    @DisplayName("API-11: GET /products/{id}/deductions - Tính lượng trừ kho trả về 200 OK")
    void calculateDeductions_Returns200() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        MaterialDeductionDto deduction = new MaterialDeductionDto(
                matId, "Cốt Trà", new BigDecimal("60.000"), "g", new BigDecimal("0.060"), "kg"
        );

        when(recipeService.calculateDeductions(eq(productId), eq(new BigDecimal("2"))))
                .thenReturn(List.of(deduction));

        mockMvc.perform(get("/api/v1/recipes/products/{productId}/deductions", productId)
                        .param("quantity", "2"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success", is(true)))
                .andExpect(jsonPath("$.data", hasSize(1)))
                .andExpect(jsonPath("$.data[0].totalStockDeduction", is(0.060)));
    }
}
