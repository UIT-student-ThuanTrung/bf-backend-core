package com.bf.recipe.service;

import com.bf.recipe.client.CatalogIntegrationClient;
import com.bf.recipe.client.InventoryIntegrationClient;
import com.bf.recipe.client.dto.ProductDto;
import com.bf.recipe.client.dto.RawMaterialDto;
import com.bf.recipe.dto.MaterialDeductionDto;
import com.bf.recipe.dto.RecipeDetailDto;
import com.bf.recipe.dto.RecipeItemCommand;
import com.bf.recipe.dto.SaveProductRecipeCommand;
import com.bf.recipe.entity.ProductRecipe;
import com.bf.recipe.exception.DuplicateRecipeItemException;
import com.bf.recipe.exception.InvalidRecipeException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.recipe.repository.ProductRecipeRepository;
import com.bf.recipe.service.impl.RecipeServiceImpl;
import com.bf.recipe.uom.UnitConversionEngine;
import com.bf.recipe.uom.UnitConversionResult;
import com.bf.recipe.uom.UnitFamily;
import com.bf.recipe.uom.exception.IncompatibleUnitException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@DisplayName("Unit Test: RecipeService - Nghiệp vụ định lượng công thức nguyên liệu thô (BOM)")
class RecipeServiceTest {

    @Mock
    private ProductRecipeRepository recipeRepository;

    @Mock
    private CatalogIntegrationClient catalogClient;

    @Mock
    private InventoryIntegrationClient inventoryClient;

    @Mock
    private UnitConversionEngine unitConversionEngine;

    @Mock
    private PlatformTransactionManager transactionManager;

    private RecipeService recipeService;

    @BeforeEach
    void setUp() {
        lenient().when(transactionManager.getTransaction(any(TransactionDefinition.class)))
                .thenReturn(new SimpleTransactionStatus());
        recipeService = new RecipeServiceImpl(
                recipeRepository,
                catalogClient,
                inventoryClient,
                unitConversionEngine,
                transactionManager
        );
    }

    @Test
    @DisplayName("RECIPE-01: Thiết lập công thức thành công cho món ăn với nhiều nguyên liệu (Happy Path)")
    void saveOrUpdateRecipe_Success() {
        UUID productId = UUID.randomUUID();
        UUID matTeaId = UUID.randomUUID();
        UUID matMilkId = UUID.randomUUID();

        SaveProductRecipeCommand command = new SaveProductRecipeCommand(
                productId,
                List.of(
                        new RecipeItemCommand(matTeaId, new BigDecimal("30.0"), "g"),
                        new RecipeItemCommand(matMilkId, new BigDecimal("40.0"), "ml")
                )
        );

        ProductDto mockProduct = new ProductDto(productId, "TS-OLONG", "Trà Sữa Ô Long", new BigDecimal("35000"), "Ly", "AVAILABLE");
        when(catalogClient.getProductByIdOrThrow(productId)).thenReturn(mockProduct);

        RawMaterialDto mockTea = new RawMaterialDto(
                matTeaId, "MAT-TEA", "Cốt Trà Ô Long", "kg", new BigDecimal("25.0"), new BigDecimal("5.0"));
        RawMaterialDto mockMilk = new RawMaterialDto(
                matMilkId, "MAT-MILK", "Sữa Tươi", "lít", new BigDecimal("50.0"), new BigDecimal("10.0"));
        when(inventoryClient.getRawMaterialByIdOrThrow(matTeaId)).thenReturn(mockTea);
        when(inventoryClient.getRawMaterialByIdOrThrow(matMilkId)).thenReturn(mockMilk);

        when(unitConversionEngine.calculateConversionFactor("kg", "g", null))
                .thenReturn(new UnitConversionResult("kg", "g", UnitFamily.MASS, new BigDecimal("1000.0000")));
        when(unitConversionEngine.calculateConversionFactor("lít", "ml", null))
                .thenReturn(new UnitConversionResult("lít", "ml", UnitFamily.VOLUME, new BigDecimal("1000.0000")));

        when(unitConversionEngine.convertToStockQuantity(new BigDecimal("30.000"), new BigDecimal("1000.0000")))
                .thenReturn(new BigDecimal("0.030"));
        when(unitConversionEngine.convertToStockQuantity(new BigDecimal("40.000"), new BigDecimal("1000.0000")))
                .thenReturn(new BigDecimal("0.040"));

        RecipeDetailDto result = recipeService.saveOrUpdateRecipe(command);

        assertThat(result).isNotNull();
        assertThat(result.sellingProductId()).isEqualTo(productId);
        assertThat(result.productCode()).isEqualTo("TS-OLONG");
        assertThat(result.productName()).isEqualTo("Trà Sữa Ô Long");
        assertThat(result.productUnit()).isEqualTo("Ly");
        assertThat(result.items()).hasSize(2);

        // Kiểm tra item trà
        var teaItem = result.items().get(0);
        assertThat(teaItem.rawMaterialId()).isEqualTo(matTeaId);
        assertThat(teaItem.rawMaterialCode()).isEqualTo("MAT-TEA");
        assertThat(teaItem.rawMaterialName()).isEqualTo("Cốt Trà Ô Long");
        assertThat(teaItem.recipeQuantity()).isEqualByComparingTo(new BigDecimal("30.000"));
        assertThat(teaItem.recipeUnit()).isEqualTo("g");
        assertThat(teaItem.stockUnit()).isEqualTo("kg");
        assertThat(teaItem.conversionFactor()).isEqualByComparingTo(new BigDecimal("1000.0000"));
        assertThat(teaItem.stockEquivalentQuantity()).isEqualByComparingTo(new BigDecimal("0.030"));

        // Xác thực nguyên tử: xóa cũ trước, lưu mới sau
        verify(recipeRepository).deleteBySellingProductId(productId);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<List<ProductRecipe>> captor = ArgumentCaptor.forClass(List.class);
        verify(recipeRepository).saveAll(captor.capture());
        assertThat(captor.getValue()).hasSize(2);
    }

    @Test
    @DisplayName("RECIPE-02: Ném DuplicateRecipeItemException khi gửi 2 nguyên liệu trùng nhau trong cùng một món")
    void saveOrUpdateRecipe_ThrowsDuplicateRecipeItemException_WhenDuplicateMaterial() {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        SaveProductRecipeCommand command = new SaveProductRecipeCommand(
                productId,
                List.of(
                        new RecipeItemCommand(matId, new BigDecimal("30.0"), "g"),
                        new RecipeItemCommand(matId, new BigDecimal("20.0"), "g")
                )
        );

        assertThatThrownBy(() -> recipeService.saveOrUpdateRecipe(command))
                .isInstanceOf(DuplicateRecipeItemException.class)
                .hasMessageContaining("trùng lặp");

        verify(recipeRepository, never()).deleteBySellingProductId(any());
        verify(recipeRepository, never()).saveAll(any());
    }

    @Test
    @DisplayName("RECIPE-03: Ném InvalidRecipeException khi số lượng định lượng <= 0 hoặc đơn vị rỗng")
    void saveOrUpdateRecipe_ThrowsInvalidRecipeException_WhenInvalidQuantityOrUnit() {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        SaveProductRecipeCommand invalidQuantityCommand = new SaveProductRecipeCommand(
                productId,
                List.of(new RecipeItemCommand(matId, BigDecimal.ZERO, "g"))
        );

        assertThatThrownBy(() -> recipeService.saveOrUpdateRecipe(invalidQuantityCommand))
                .isInstanceOf(InvalidRecipeException.class)
                .hasMessageContaining("lớn hơn 0");

        SaveProductRecipeCommand emptyUnitCommand = new SaveProductRecipeCommand(
                productId,
                List.of(new RecipeItemCommand(matId, new BigDecimal("10.0"), "   "))
        );

        assertThatThrownBy(() -> recipeService.saveOrUpdateRecipe(emptyUnitCommand))
                .isInstanceOf(InvalidRecipeException.class)
                .hasMessageContaining("không được để trống");
    }

    @Test
    @DisplayName("RECIPE-04: Ném ResourceNotFoundException khi món bán không tồn tại trong Catalog")
    void saveOrUpdateRecipe_ThrowsResourceNotFoundException_WhenProductNotFound() {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        SaveProductRecipeCommand command = new SaveProductRecipeCommand(
                productId,
                List.of(new RecipeItemCommand(matId, new BigDecimal("30.0"), "g"))
        );

        when(catalogClient.getProductByIdOrThrow(productId))
                .thenThrow(new ResourceNotFoundException("Món bán không tồn tại"));

        assertThatThrownBy(() -> recipeService.saveOrUpdateRecipe(command))
                .isInstanceOf(ResourceNotFoundException.class);

        verify(recipeRepository, never()).deleteBySellingProductId(any());
        verify(recipeRepository, never()).saveAll(any());
    }

    @Test
    @DisplayName("RECIPE-05: Ném IncompatibleUnitException khi đơn vị công thức không tương thích với đơn vị lưu kho")
    void saveOrUpdateRecipe_ThrowsIncompatibleUnitException_WhenUnitMismatch() {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        SaveProductRecipeCommand command = new SaveProductRecipeCommand(
                productId,
                List.of(new RecipeItemCommand(matId, new BigDecimal("30.0"), "ml"))
        );

        when(catalogClient.getProductByIdOrThrow(productId))
                .thenReturn(new ProductDto(productId, "TS-OLONG", "Trà Sữa", BigDecimal.TEN, "Ly", "AVAILABLE"));
        when(inventoryClient.getRawMaterialByIdOrThrow(matId))
                .thenReturn(new RawMaterialDto(matId, "MAT-TEA", "Trà", "kg", BigDecimal.TEN, BigDecimal.ONE));

        when(unitConversionEngine.calculateConversionFactor("kg", "ml", null))
                .thenThrow(new IncompatibleUnitException("Không thể quy đổi giữa kg (MASS) và ml (VOLUME)"));

        assertThatThrownBy(() -> recipeService.saveOrUpdateRecipe(command))
                .isInstanceOf(IncompatibleUnitException.class);

        // Đảm bảo rollback sạch, DB không bị sửa đổi
        verify(recipeRepository, never()).deleteBySellingProductId(any());
        verify(recipeRepository, never()).saveAll(any());
    }

    @Test
    @DisplayName("RECIPE-06: Tra cứu chi tiết công thức làm giàu thành công khi món đã có định lượng")
    void getRecipeBySellingProductId_ReturnsRecipeDetail_WhenFound() {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        ProductRecipe recipe = ProductRecipe.builder()
                .id(UUID.randomUUID())
                .sellingProductId(productId)
                .rawMaterialId(matId)
                .quantity(new BigDecimal("30.000"))
                .unit("g")
                .conversionFactor(new BigDecimal("1000.0000"))
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        when(recipeRepository.findBySellingProductId(productId)).thenReturn(List.of(recipe));
        when(catalogClient.findProductById(productId))
                .thenReturn(Optional.of(new ProductDto(productId, "TS-01", "Trà Sữa Ô Long", new BigDecimal("30000"), "Ly", "AVAILABLE")));
        when(inventoryClient.findRawMaterialById(matId))
                .thenReturn(Optional.of(new RawMaterialDto(matId, "TEA-01", "Cốt Trà", "kg", new BigDecimal("10"), new BigDecimal("1"))));
        when(unitConversionEngine.convertToStockQuantity(new BigDecimal("30.000"), new BigDecimal("1000.0000")))
                .thenReturn(new BigDecimal("0.030"));

        Optional<RecipeDetailDto> resultOpt = recipeService.getRecipeBySellingProductId(productId);

        assertThat(resultOpt).isPresent();
        RecipeDetailDto detail = resultOpt.get();
        assertThat(detail.sellingProductId()).isEqualTo(productId);
        assertThat(detail.productName()).isEqualTo("Trà Sữa Ô Long");
        assertThat(detail.items()).hasSize(1);
        assertThat(detail.items().get(0).stockEquivalentQuantity()).isEqualByComparingTo(new BigDecimal("0.030"));
    }

    @Test
    @DisplayName("RECIPE-07: getRecipeBySellingProductId trả về Optional.empty() khi món chưa có định lượng")
    void getRecipeBySellingProductId_ReturnsEmpty_WhenNoRecipe() {
        UUID productId = UUID.randomUUID();
        when(recipeRepository.findBySellingProductId(productId)).thenReturn(Collections.emptyList());

        Optional<RecipeDetailDto> resultOpt = recipeService.getRecipeBySellingProductId(productId);

        assertThat(resultOpt).isEmpty();
    }

    @Test
    @DisplayName("RECIPE-08: Xóa toàn bộ công thức theo sellingProductId thành công")
    void deleteRecipeBySellingProductId_Success() {
        UUID productId = UUID.randomUUID();
        when(recipeRepository.deleteBySellingProductId(productId)).thenReturn(1L);
        recipeService.deleteRecipeBySellingProductId(productId);
        verify(recipeRepository).deleteBySellingProductId(productId);
    }

    @Test
    @DisplayName("RECIPE-09: Xóa một nguyên liệu lẻ khỏi công thức thành công")
    void deleteRecipeItem_Success() {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();
        ProductRecipe recipe = ProductRecipe.builder()
                .sellingProductId(productId)
                .rawMaterialId(matId)
                .build();

        when(recipeRepository.findBySellingProductIdAndRawMaterialId(productId, matId))
                .thenReturn(Optional.of(recipe));

        recipeService.deleteRecipeItem(productId, matId);

        verify(recipeRepository).delete(recipe);
    }

    @Test
    @DisplayName("RECIPE-10: Tính toán lượng trừ kho chính xác khi bán N phần món ăn")
    void calculateDeductions_Success() {
        UUID productId = UUID.randomUUID();
        UUID matId = UUID.randomUUID();

        ProductRecipe recipe = ProductRecipe.builder()
                .sellingProductId(productId)
                .rawMaterialId(matId)
                .quantity(new BigDecimal("30.000"))
                .unit("g")
                .conversionFactor(new BigDecimal("1000.0000"))
                .build();

        when(recipeRepository.findBySellingProductId(productId)).thenReturn(List.of(recipe));
        when(inventoryClient.findRawMaterialById(matId))
                .thenReturn(Optional.of(new RawMaterialDto(matId, "TEA-01", "Cốt Trà", "kg", BigDecimal.TEN, BigDecimal.ONE)));

        // Khi bán 3 ly: tổng lượng tiêu hao = 30 * 3 = 90g
        when(unitConversionEngine.convertToStockQuantity(new BigDecimal("90.000"), new BigDecimal("1000.0000")))
                .thenReturn(new BigDecimal("0.090"));

        List<MaterialDeductionDto> deductions = recipeService.calculateDeductions(productId, new BigDecimal("3"));

        assertThat(deductions).hasSize(1);
        MaterialDeductionDto deduction = deductions.get(0);
        assertThat(deduction.rawMaterialId()).isEqualTo(matId);
        assertThat(deduction.rawMaterialName()).isEqualTo("Cốt Trà");
        assertThat(deduction.totalRecipeQuantity()).isEqualByComparingTo(new BigDecimal("90.000"));
        assertThat(deduction.recipeUnit()).isEqualTo("g");
        assertThat(deduction.totalStockDeduction()).isEqualByComparingTo(new BigDecimal("0.090"));
        assertThat(deduction.stockUnit()).isEqualTo("kg");
    }
}

