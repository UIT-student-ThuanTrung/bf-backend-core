package com.bf.recipe.service.impl;

import org.springframework.security.access.AccessDeniedException;
import com.bf.common.exception.BadRequestException;

import com.bf.recipe.client.CatalogIntegrationClient;
import com.bf.recipe.client.InventoryIntegrationClient;
import com.bf.recipe.client.dto.ProductDto;
import com.bf.recipe.client.dto.RawMaterialDto;
import com.bf.recipe.dto.MaterialDeductionDto;
import com.bf.recipe.dto.RecipeDetailDto;
import com.bf.recipe.dto.RecipeItemCommand;
import com.bf.recipe.dto.RecipeItemDetailDto;
import com.bf.recipe.dto.SaveProductRecipeCommand;
import com.bf.recipe.entity.ProductRecipe;
import com.bf.recipe.exception.DuplicateRecipeItemException;
import com.bf.recipe.exception.InvalidRecipeException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.recipe.repository.ProductRecipeRepository;
import com.bf.recipe.service.RecipeService;
import com.bf.recipe.uom.UnitConversionEngine;
import com.bf.recipe.uom.UnitConversionResult;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Hiện thực nghiệp vụ quản lý công thức định lượng nguyên liệu thô (BOM).
 * Tuân thủ cơ chế Two-Phase Execution:
 * - Pha 1: Xác thực tiền điều kiện, gọi REST chéo và tính toán quy đổi UoM (ngoài Transaction).
 * - Pha 2: Ghi dữ liệu nguyên tử (delete cũ + saveAll mới) trong 1 Database Transaction duy nhất qua TransactionTemplate.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RecipeServiceImpl implements RecipeService {

    private final ProductRecipeRepository recipeRepository;
    private final CatalogIntegrationClient catalogClient;
    private final InventoryIntegrationClient inventoryClient;
    private final UnitConversionEngine unitConversionEngine;
    private final PlatformTransactionManager transactionManager;

    @Override
    public RecipeDetailDto saveOrUpdateRecipe(SaveProductRecipeCommand command) {
        // --- 1. Kiểm tra tiền điều kiện (Invariants Validation) ---
        validateCommand(command);

        UUID productId = command.sellingProductId();
        List<RecipeItemCommand> items = command.items();

        // --- 2. Pha 1: External Validations & UoM Conversion (Ngoài DB Transaction) ---
        // 2.1. Xác thực món bán tồn tại trong catalog-service
        ProductDto product = catalogClient.getProductByIdOrThrow(productId);

        // 2.2. Xác thực từng nguyên liệu thô và tính toán hệ số quy đổi
        List<PreparedRecipeItem> preparedItems = new ArrayList<>();
        List<ProductRecipe> entitiesToSave = new ArrayList<>();

        for (RecipeItemCommand item : items) {
            RawMaterialDto rawMaterial = inventoryClient.getRawMaterialByIdOrThrow(item.rawMaterialId());
            if (!rawMaterial.isActive()) {
                throw new BadRequestException("Nguyên liệu đã ẩn không được chọn cho công thức mới.");
            }

            UnitConversionResult conversionResult = unitConversionEngine.calculateConversionFactor(
                    rawMaterial.unit(),
                    item.unit(),
                    item.customFactor()
            );

            BigDecimal roundedQuantity = item.quantity().setScale(3, RoundingMode.HALF_UP);

            ProductRecipe entity = ProductRecipe.builder()
                    .sellingProductId(productId)
                    .rawMaterialId(item.rawMaterialId())
                    .quantity(roundedQuantity)
                    .unit(conversionResult.recipeUnit())
                    .conversionFactor(conversionResult.conversionFactor())
                    .build();

            entitiesToSave.add(entity);

            BigDecimal stockEquivalent = unitConversionEngine.convertToStockQuantity(
                    roundedQuantity,
                    conversionResult.conversionFactor()
            );

            preparedItems.add(new PreparedRecipeItem(
                    item.rawMaterialId(),
                    rawMaterial.materialCode(),
                    rawMaterial.materialName(),
                    roundedQuantity,
                    conversionResult.recipeUnit(),
                    rawMaterial.unit(),
                    conversionResult.conversionFactor(),
                    stockEquivalent
            ));
        }

        // --- 3. Pha 2: Atomic DB Persistence (Trong 1 Transaction duy nhất) ---
        TransactionTemplate txTemplate = new TransactionTemplate(transactionManager);
        Instant updatedAt = txTemplate.execute(status -> {
            log.info("Thay thế công thức định lượng nguyên tử cho món: {}", productId);
            recipeRepository.deleteBySellingProductId(productId);
            recipeRepository.saveAll(entitiesToSave);
            return Instant.now();
        });

        // --- 4. Đóng gói Enriched DTO trả về ---
        List<RecipeItemDetailDto> itemDtos = preparedItems.stream()
                .map(p -> new RecipeItemDetailDto(
                        p.rawMaterialId(),
                        p.rawMaterialCode(),
                        p.rawMaterialName(),
                        p.recipeQuantity(),
                        p.recipeUnit(),
                        p.stockUnit(),
                        p.conversionFactor(),
                        p.stockEquivalentQuantity()
                ))
                .toList();

        return new RecipeDetailDto(
                productId,
                product.productCode(),
                product.name(),
                product.unit(),
                updatedAt,
                itemDtos
        );
    }

    @Override
    public Optional<RecipeDetailDto> getRecipeBySellingProductId(UUID sellingProductId) {
        if (sellingProductId == null) {
            return Optional.empty();
        }

        List<ProductRecipe> recipes = recipeRepository.findBySellingProductId(sellingProductId);
        if (recipes.isEmpty()) {
            return Optional.empty();
        }

        // Làm giàu thông tin món ăn từ catalog-service
        Optional<ProductDto> productOpt = catalogClient.findProductById(sellingProductId);
        String productCode = productOpt.map(ProductDto::productCode).orElse(null);
        String productName = productOpt.map(ProductDto::name).orElse("Món " + sellingProductId);
        String productUnit = productOpt.map(ProductDto::unit).orElse(null);
        Instant updatedAt = recipes.stream()
                .map(ProductRecipe::getUpdatedAt)
                .max(Instant::compareTo)
                .orElse(Instant.now());

        // Làm giàu thông tin nguyên liệu từ inventory-service
        List<RecipeItemDetailDto> itemDtos = recipes.stream()
                .map(r -> {
                    Optional<RawMaterialDto> matOpt = inventoryClient.findRawMaterialById(r.getRawMaterialId());
                    String matCode = matOpt.map(RawMaterialDto::materialCode).orElse(null);
                    String matName = matOpt.map(RawMaterialDto::materialName).orElse("Nguyên liệu " + r.getRawMaterialId());
                    String stockUnit = matOpt.map(RawMaterialDto::unit).orElse(r.getUnit());

                    BigDecimal stockEquivalent = unitConversionEngine.convertToStockQuantity(
                            r.getQuantity(),
                            r.getConversionFactor()
                    );

                    return new RecipeItemDetailDto(
                            r.getRawMaterialId(),
                            matCode,
                            matName,
                            r.getQuantity(),
                            r.getUnit(),
                            stockUnit,
                            r.getConversionFactor(),
                            stockEquivalent
                    );
                })
                .toList();

        return Optional.of(new RecipeDetailDto(
                sellingProductId,
                productCode,
                productName,
                productUnit,
                updatedAt,
                itemDtos
        ));
    }

    @Override
    @Transactional
    public void deleteRecipeBySellingProductId(UUID sellingProductId) {
        if (sellingProductId == null) {
            return;
        }
        log.info("Xóa toàn bộ định lượng công thức của món: {}", sellingProductId);
        if (recipeRepository.deleteBySellingProductId(sellingProductId) == 0) {
            throw unavailableRecipe();
        }
    }

    @Override
    @Transactional
    public void deleteRecipeItem(UUID sellingProductId, UUID rawMaterialId) {
        if (sellingProductId == null || rawMaterialId == null) {
            return;
        }
        log.info("Xóa nguyên liệu {} khỏi công thức của món: {}", rawMaterialId, sellingProductId);
        var item = recipeRepository.findBySellingProductIdAndRawMaterialId(sellingProductId, rawMaterialId)
                .orElseThrow(this::unavailableRecipe);
        recipeRepository.delete(item);
    }

    private AccessDeniedException unavailableRecipe() {
        log.warn("Recipe deletion denied because no row is visible in this tenant");
        return new AccessDeniedException("Recipe unavailable");
    }

    @Override
    public List<MaterialDeductionDto> calculateDeductions(UUID sellingProductId, BigDecimal orderQuantity) {
        if (sellingProductId == null || orderQuantity == null || orderQuantity.compareTo(BigDecimal.ZERO) <= 0) {
            return Collections.emptyList();
        }

        List<ProductRecipe> recipes = recipeRepository.findBySellingProductId(sellingProductId);
        if (recipes.isEmpty()) {
            throw new ResourceNotFoundException("Món ăn chưa được thiết lập công thức định lượng (ID: " + sellingProductId + ")");
        }

        return recipes.stream()
                .map(r -> {
                    BigDecimal totalRecipeQuantity = r.getQuantity().multiply(orderQuantity);
                    BigDecimal totalStockDeduction = unitConversionEngine.convertToStockQuantity(
                            totalRecipeQuantity,
                            r.getConversionFactor()
                    );

                    Optional<RawMaterialDto> matOpt = inventoryClient.findRawMaterialById(r.getRawMaterialId());
                    String matName = matOpt.map(RawMaterialDto::materialName).orElse("Nguyên liệu " + r.getRawMaterialId());
                    String stockUnit = matOpt.map(RawMaterialDto::unit).orElse(r.getUnit());

                    return new MaterialDeductionDto(
                            r.getRawMaterialId(),
                            matName,
                            totalRecipeQuantity,
                            r.getUnit(),
                            totalStockDeduction,
                            stockUnit
                    );
                })
                .toList();
    }

    private void validateCommand(SaveProductRecipeCommand command) {
        if (command == null) {
            throw new InvalidRecipeException("Yêu cầu thiết lập công thức không được null.");
        }
        if (command.sellingProductId() == null) {
            throw new InvalidRecipeException("Mã món ăn (sellingProductId) không được để trống.");
        }
        if (command.items() == null || command.items().isEmpty()) {
            throw new InvalidRecipeException("Danh sách nguyên liệu định lượng không được để trống.");
        }

        // Kiểm tra nguyên liệu trùng lặp trong cùng 1 request
        Set<UUID> uniqueMaterialIds = new HashSet<>();
        for (RecipeItemCommand item : command.items()) {
            if (item == null) {
                throw new InvalidRecipeException("Dòng nguyên liệu không được null.");
            }
            if (item.rawMaterialId() == null) {
                throw new InvalidRecipeException("Mã nguyên liệu (rawMaterialId) không được để trống.");
            }
            if (item.quantity() == null || item.quantity().compareTo(BigDecimal.ZERO) <= 0) {
                throw new InvalidRecipeException("Định lượng nguyên liệu phải lớn hơn 0 (ID: " + item.rawMaterialId() + ").");
            }
            if (item.unit() == null || item.unit().isBlank()) {
                throw new InvalidRecipeException("Đơn vị định lượng không được để trống (ID: " + item.rawMaterialId() + ").");
            }
            if (!uniqueMaterialIds.add(item.rawMaterialId())) {
                throw new DuplicateRecipeItemException(
                        "Nguyên liệu bị khai báo trùng lặp trong cùng một công thức (ID: " + item.rawMaterialId() + ").");
            }
        }
    }

    private record PreparedRecipeItem(
            UUID rawMaterialId,
            String rawMaterialCode,
            String rawMaterialName,
            BigDecimal recipeQuantity,
            String recipeUnit,
            String stockUnit,
            BigDecimal conversionFactor,
            BigDecimal stockEquivalentQuantity
    ) {
    }
}

