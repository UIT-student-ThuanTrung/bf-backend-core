package com.bf.catalog.service;

import com.bf.catalog.dto.request.BatchAvailabilityCheckRequest;
import com.bf.catalog.dto.request.BatchBranchAvailabilityRequest;
import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.request.VariantRequest;
import com.bf.catalog.dto.response.BatchAvailabilityCheckResponse;
import com.bf.catalog.dto.response.BranchAvailabilityResponse;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductAvailabilityLog;
import com.bf.catalog.entity.ProductBranchSetting;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.AvailabilityAction;
import com.bf.catalog.entity.enums.CategoryStatus;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.entity.enums.UnavailableReason;
import com.bf.catalog.mapper.ProductMapper;
import com.bf.catalog.repository.CategoryRepository;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductAvailabilityLogRepository;
import com.bf.catalog.repository.ProductBranchSettingRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.catalog.service.impl.ProductServiceImpl;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.multitenancy.TenantContextHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.jpa.domain.Specification;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.argThat;
import static org.mockito.Mockito.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ProductServiceTest {

    @Mock
    private ProductRepository productRepository;

    @Mock
    private CategoryRepository categoryRepository;

    @Mock
    private ProductVariantRepository productVariantRepository;

    @Mock
    private OptionItemRepository optionItemRepository;

    @Mock
    private ProductBranchSettingRepository productBranchSettingRepository;

    @Mock
    private ProductAvailabilityLogRepository productAvailabilityLogRepository;

    @Spy
    private ProductMapper productMapper = Mappers.getMapper(ProductMapper.class);

    @Mock
    private PriceActivity priceActivity;

    @InjectMocks
    private ProductServiceImpl productService;

    private UUID tenantId;
    private UUID categoryId;
    private UUID productId;
    private UUID toppingId;
    private Category category;
    private Product product;
    private Product toppingProduct;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        categoryId = UUID.randomUUID();
        productId = UUID.randomUUID();
        toppingId = UUID.randomUUID();

        TenantContextHolder.setTenantId(tenantId);

        category = Category.builder()
                .id(categoryId)
                .tenantId(tenantId)
                .categoryCode("DM-TRASUA")
                .categoryName("Trà Sữa")
                .status(CategoryStatus.ACTIVE)
                .build();

        product = Product.builder()
                .id(productId)
                .tenantId(tenantId)
                .category(category)
                .productCode("SP-TRASUATAC")
                .productName("Trà sữa Tắc")
                .price(new BigDecimal("35000.0"))
                .unit("Ly")
                .isTopping(false)
                .status(ProductStatus.ACTIVE)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();

        toppingProduct = Product.builder()
                .id(toppingId)
                .tenantId(tenantId)
                .category(category)
                .productCode("TOP-TCDEN")
                .productName("Trân châu đen")
                .price(new BigDecimal("5000.0"))
                .unit("Phần")
                .isTopping(true)
                .status(ProductStatus.ACTIVE)
                .build();
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("Create product: success with default variant when no variants provided")
    void createProduct_success_withDefaultVariant() {
        CreateProductRequest request = new CreateProductRequest(
                categoryId, "SP-TRASUATAC", "Trà sữa Tắc",
                new BigDecimal("35000.0"), "Ly", null, null, false, null
        );

        when(productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, "SP-TRASUATAC"))
                .thenReturn(false);
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.of(category));
        when(productRepository.save(any(Product.class)))
                .thenReturn(product);

        ProductVariant defaultVariant = ProductVariant.builder()
                .id(UUID.randomUUID())
                .product(product)
                .sizeCode("DEFAULT")
                .sizeName("Tiêu chuẩn")
                .basePrice(new BigDecimal("35000.0"))
                .isActive(true)
                .build();

        when(productVariantRepository.findByProductIdAndSizeCode(productId, "DEFAULT"))
                .thenReturn(Optional.empty());
        when(productVariantRepository.save(any(ProductVariant.class)))
                .thenReturn(defaultVariant);

        ProductResponse response = productService.createProduct(request);

        assertThat(response).isNotNull();
        assertThat(response.productName()).isEqualTo("Trà sữa Tắc");
        assertThat(response.productCode()).isEqualTo("SP-TRASUATAC");
        assertThat(response.variants()).hasSize(1);
        assertThat(response.variants().get(0).sizeCode()).isEqualTo("DEFAULT");

        verify(productRepository).save(any(Product.class));
        verify(productVariantRepository).save(any(ProductVariant.class));
    }

    @Test
    @DisplayName("Create product: duplicate product code throws DuplicateResourceException")
    void createProduct_duplicateCode_throwsException() {
        CreateProductRequest request = new CreateProductRequest(
                categoryId, "SP-TRASUATAC", "Trà sữa Tắc",
                new BigDecimal("35000.0"), "Ly", null, null, false, null
        );

        when(productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, "SP-TRASUATAC"))
                .thenReturn(true);

        assertThatThrownBy(() -> productService.createProduct(request))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("already exists in this store");

        verify(productRepository, never()).save(any(Product.class));
    }

    @Test
    @DisplayName("Get product by ID: success")
    void getProductById_success() {
        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));

        ProductVariant defaultVariant = ProductVariant.builder()
                .id(UUID.randomUUID())
                .product(product)
                .sizeCode("DEFAULT")
                .sizeName("Tiêu chuẩn")
                .basePrice(new BigDecimal("35000.0"))
                .isActive(true)
                .build();

        when(productVariantRepository.findByProductIdOrderBySortOrderAsc(productId))
                .thenReturn(List.of(defaultVariant));

        ProductResponse response = productService.getProductById(productId);

        assertThat(response).isNotNull();
        assertThat(response.productCode()).isEqualTo("SP-TRASUATAC");
        assertThat(response.variants()).hasSize(1);
    }

    @Test
    @DisplayName("Get products: success filtering")
    void getProducts_success() {
        when(productRepository.findAll(any(Specification.class)))
                .thenReturn(List.of(product));

        ProductVariant defaultVariant = ProductVariant.builder()
                .id(UUID.randomUUID())
                .product(product)
                .sizeCode("DEFAULT")
                .sizeName("Tiêu chuẩn")
                .basePrice(new BigDecimal("35000.0"))
                .isActive(true)
                .build();

        when(productVariantRepository.findByProductIdInOrderBySortOrderAsc(List.of(productId)))
                .thenReturn(List.of(defaultVariant));

        List<ProductResponse> responses = productService.getProducts(categoryId, false, ProductStatus.ACTIVE, null);

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).productCode()).isEqualTo("SP-TRASUATAC");
        assertThat(responses.get(0).variants()).hasSize(1);
    }

    @Test
    @DisplayName("Update product: success without code collision")
    void updateProduct_success() {
        UpdateProductRequest request = new UpdateProductRequest(
                categoryId, "SP-TRASUAKHONGLO", "Trà sữa Khổng Lồ",
                new BigDecimal("45000.0"), "Ly", null, null, false, ProductStatus.ACTIVE
        );

        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));
        when(productRepository.existsByTenantIdAndProductCodeIgnoreCaseAndIdNot(tenantId, "SP-TRASUAKHONGLO", productId))
                .thenReturn(false);
        when(productRepository.save(any(Product.class)))
                .thenReturn(product);

        ProductVariant standard = ProductVariant.builder().sizeCode("DEFAULT")
                .basePrice(new BigDecimal("35000")).build();
        ProductVariant large = ProductVariant.builder().sizeCode("L")
                .basePrice(new BigDecimal("52000")).build();
        when(productVariantRepository.findByProductIdOrderBySortOrderAsc(productId))
                .thenReturn(List.of(standard, large));

        ProductResponse response = productService.updateProduct(productId, request);
        verify(priceActivity).prepare();

        assertThat(response).isNotNull();
        assertThat(standard.getBasePrice()).isEqualByComparingTo("45000");
        assertThat(large.getBasePrice()).isEqualByComparingTo("52000");
        verify(productRepository).save(any(Product.class));
    }

    @Test
    @DisplayName("Update product with variants: removes old variants and upserts new ones")
    void updateProduct_syncVariants_removesOldAndAddsNew() {
        ProductVariant oldVariant = ProductVariant.builder()
                .id(UUID.randomUUID())
                .product(product)
                .sizeCode("DEFAULT")
                .sizeName("Tiêu chuẩn")
                .basePrice(new BigDecimal("35000.0"))
                .isActive(true)
                .build();

        UpdateProductRequest request = new UpdateProductRequest(
                categoryId, "SP-TRASUATAC", "Trà sữa Tắc",
                new BigDecimal("35000.0"), "Ly", null,
                List.of(
                        new VariantRequest("M", "Size Vừa", new BigDecimal("35000.0"), 0),
                        new VariantRequest("L", "Size Lớn", new BigDecimal("42000.0"), 1)
                ),
                false, ProductStatus.ACTIVE
        );

        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));
        when(productRepository.existsByTenantIdAndProductCodeIgnoreCaseAndIdNot(tenantId, "SP-TRASUATAC", productId))
                .thenReturn(false);
        when(productRepository.save(any(Product.class)))
                .thenReturn(product);
        when(productVariantRepository.findByProductId(productId))
                .thenReturn(List.of(oldVariant));
        when(productVariantRepository.save(any(ProductVariant.class)))
                .thenAnswer(inv -> inv.getArgument(0));

        ProductResponse response = productService.updateProduct(productId, request);
        verify(priceActivity).prepare();

        assertThat(response).isNotNull();
        verify(productVariantRepository).deleteAll(argThat((List<ProductVariant> list) ->
                list.stream().anyMatch(v -> "DEFAULT".equals(v.getSizeCode()))
        ));
        verify(productVariantRepository, times(2)).save(any(ProductVariant.class));
    }

    @Test
    @DisplayName("Update product with duplicate sizeCode: throws BadRequestException")
    void updateProduct_syncVariants_duplicateSizeCode_throwsBadRequest() {
        UpdateProductRequest request = new UpdateProductRequest(
                categoryId, "SP-TRASUATAC", "Trà sữa Tắc",
                new BigDecimal("35000.0"), "Ly", null,
                List.of(
                        new VariantRequest("M", "Size Vừa 1", new BigDecimal("35000.0"), 0),
                        new VariantRequest("m", "Size Vừa 2", new BigDecimal("38000.0"), 1)
                ),
                false, ProductStatus.ACTIVE
        );

        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));
        when(productRepository.existsByTenantIdAndProductCodeIgnoreCaseAndIdNot(tenantId, "SP-TRASUATAC", productId))
                .thenReturn(false);
        when(productRepository.save(any(Product.class)))
                .thenReturn(product);
        when(productVariantRepository.findByProductId(productId))
                .thenReturn(Collections.emptyList());

        assertThatThrownBy(() -> productService.updateProduct(productId, request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Duplicate sizeCode");
    }

    @Test
    @DisplayName("Update product status: successfully updates status")
    void updateProductStatus_success() {
        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));
        when(productRepository.save(any(Product.class)))
                .thenReturn(product);

        ProductResponse response = productService.updateProductStatus(productId, ProductStatus.OUT_OF_STOCK);

        assertThat(response).isNotNull();
        verify(productRepository).save(any(Product.class));
    }

    @Test
    @DisplayName("Delete product: throws BadRequestException when topping is linked to option groups")
    void deleteProduct_toppingLinked_throwsException() {
        when(productRepository.findByIdAndTenantId(toppingId, tenantId))
                .thenReturn(Optional.of(toppingProduct));
        when(optionItemRepository.findByTenantIdAndItemCode(tenantId, "TOP-TCDEN"))
                .thenReturn(List.of(OptionItem.builder().itemCode("TOP-TCDEN").build()));

        assertThatThrownBy(() -> productService.deleteProduct(toppingId))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Cannot delete topping product because it is currently linked to 1 option group(s)");

        verify(productRepository, never()).delete(any(Product.class));
    }

    @Test
    @DisplayName("Delete product: success when product is not linked as topping")
    void deleteProduct_normalProduct_success() {
        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));

        productService.deleteProduct(productId);

        verify(productRepository).save(product);
        verify(productRepository, org.mockito.Mockito.never()).delete(product);
        org.assertj.core.api.Assertions.assertThat(product.getStatus()).isEqualTo(ProductStatus.INACTIVE);
    }

    // ─── US-12 Specific Tests ───────────────────────────────────────────────

    @Test
    @DisplayName("US-12: Update branch availability: mark out-of-stock success")
    void updateBranchAvailability_markUnavailable_success() {
        UUID branchId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        TenantContextHolder.setBranchId(branchId);

        UpdateBranchAvailabilityRequest request = new UpdateBranchAvailabilityRequest(
                branchId,
                false,
                UnavailableReason.OUT_OF_STOCK,
                "Hết trứng gà tươi",
                null,
                true
        );

        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));

        ProductBranchSetting savedSetting = ProductBranchSetting.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .branchId(branchId)
                .product(product)
                .isAvailable(false)
                .unavailableReason(UnavailableReason.OUT_OF_STOCK)
                .reasonDetail("Hết trứng gà tươi")
                .availableAgainAt(Instant.now().plus(1, ChronoUnit.DAYS))
                .updatedBy(actorId)
                .updatedAt(Instant.now())
                .build();

        when(productBranchSettingRepository.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId))
                .thenReturn(Optional.empty());
        when(productBranchSettingRepository.save(any(ProductBranchSetting.class)))
                .thenReturn(savedSetting);

        BranchAvailabilityResponse response = productService.updateBranchAvailability(productId, request, actorId);

        assertThat(response).isNotNull();
        assertThat(response.isAvailable()).isFalse();
        assertThat(response.unavailableReason()).isEqualTo(UnavailableReason.OUT_OF_STOCK);
        assertThat(response.reasonDetail()).isEqualTo("Hết trứng gà tươi");

        verify(productBranchSettingRepository).save(any(ProductBranchSetting.class));
        verify(productAvailabilityLogRepository).save(any(ProductAvailabilityLog.class));
    }

    @Test
    @DisplayName("US-12: Update branch availability: resume serving success")
    void updateBranchAvailability_resume_success() {
        UUID branchId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();
        TenantContextHolder.setBranchId(branchId);

        UpdateBranchAvailabilityRequest request = new UpdateBranchAvailabilityRequest(
                branchId,
                true,
                null,
                null,
                null,
                false
        );

        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));

        ProductBranchSetting existingSetting = ProductBranchSetting.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .branchId(branchId)
                .product(product)
                .isAvailable(false)
                .unavailableReason(UnavailableReason.OUT_OF_STOCK)
                .build();

        ProductBranchSetting resumedSetting = ProductBranchSetting.builder()
                .id(existingSetting.getId())
                .tenantId(tenantId)
                .branchId(branchId)
                .product(product)
                .isAvailable(true)
                .updatedBy(actorId)
                .updatedAt(Instant.now())
                .build();

        when(productBranchSettingRepository.findByTenantIdAndBranchIdAndProductId(tenantId, branchId, productId))
                .thenReturn(Optional.of(existingSetting));
        when(productBranchSettingRepository.save(any(ProductBranchSetting.class)))
                .thenReturn(resumedSetting);

        BranchAvailabilityResponse response = productService.updateBranchAvailability(productId, request, actorId);

        assertThat(response).isNotNull();
        assertThat(response.isAvailable()).isTrue();
        assertThat(response.unavailableReason()).isNull();

        verify(productBranchSettingRepository).save(any(ProductBranchSetting.class));
        verify(productAvailabilityLogRepository).save(argThat(log ->
                log.getAction() == AvailabilityAction.RESUME_MANUAL));
    }

    @Test
    @DisplayName("US-12: Get products with branchId reflects branch out-of-stock")
    void getProducts_withBranchId_reflectsBranchStatus() {
        UUID branchId = UUID.randomUUID();
        TenantContextHolder.setBranchId(branchId);

        when(productRepository.findAll(any(Specification.class)))
                .thenReturn(List.of(product));

        ProductBranchSetting setting = ProductBranchSetting.builder()
                .tenantId(tenantId)
                .branchId(branchId)
                .product(product)
                .isAvailable(false)
                .unavailableReason(UnavailableReason.EQUIPMENT)
                .reasonDetail("Hỏng máy xay")
                .build();

        when(productBranchSettingRepository.findByTenantIdAndBranchIdAndProductIdIn(
                eq(tenantId), eq(branchId), any(Collection.class)))
                .thenReturn(List.of(setting));

        List<ProductResponse> responses = productService.getProducts(null, null, null, branchId);

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).isAvailable()).isFalse();
        assertThat(responses.get(0).unavailableReason()).isEqualTo("EQUIPMENT");
    }

    @Test
    @DisplayName("US-12: Batch check availability identifies out-of-stock items")
    void batchCheckAvailability_identifiesUnavailableItems() {
        UUID branchId = UUID.randomUUID();
        BatchAvailabilityCheckRequest request = new BatchAvailabilityCheckRequest(branchId, List.of(productId));

        ProductBranchSetting setting = ProductBranchSetting.builder()
                .tenantId(tenantId)
                .branchId(branchId)
                .product(product)
                .isAvailable(false)
                .unavailableReason(UnavailableReason.OUT_OF_STOCK)
                .reasonDetail("Hết nguyên liệu")
                .build();

        when(productBranchSettingRepository.findByTenantIdAndBranchIdAndProductIdIn(
                tenantId, branchId, List.of(productId)))
                .thenReturn(List.of(setting));
        when(productRepository.findByTenantIdAndIdIn(tenantId, List.of(productId)))
                .thenReturn(List.of(product));

        BatchAvailabilityCheckResponse response = productService.batchCheckAvailability(request);

        assertThat(response).isNotNull();
        assertThat(response.unavailableProducts()).hasSize(1);
        assertThat(response.unavailableProducts().get(0).productId()).isEqualTo(productId);
        assertThat(response.unavailableProducts().get(0).reason()).isEqualTo("OUT_OF_STOCK");
    }

    @Test
    @DisplayName("US-12: Auto resume expired settings updates status and logs")
    void autoResumeExpiredSettings_resumesExpiredDishes() {
        UUID branchId = UUID.randomUUID();
        ProductBranchSetting expiredSetting = ProductBranchSetting.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .branchId(branchId)
                .product(product)
                .isAvailable(false)
                .availableAgainAt(Instant.now().minus(1, ChronoUnit.HOURS))
                .build();

        when(productBranchSettingRepository.findByIsAvailableFalseAndAvailableAgainAtBefore(any(Instant.class)))
                .thenReturn(List.of(expiredSetting));

        int resumedCount = productService.autoResumeExpiredSettings();

        assertThat(resumedCount).isEqualTo(1);
        assertThat(expiredSetting.getIsAvailable()).isTrue();
        assertThat(expiredSetting.getAvailableAgainAt()).isNull();

        verify(productBranchSettingRepository).save(expiredSetting);
        verify(productAvailabilityLogRepository).save(any(ProductAvailabilityLog.class));
    }

    @Test
    @DisplayName("US-12: Batch branch availability resolves products from both productIds and categoryIds")
    void getBatchBranchAvailability_resolvesCombinedProducts() {
        UUID branchId = UUID.randomUUID();
        UUID catId = UUID.randomUUID();
        Product catProduct = Product.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .productCode("SP-CAFE")
                .productName("Cà phê Đen")
                .status(ProductStatus.ACTIVE)
                .build();

        when(productRepository.findByTenantIdAndIdIn(tenantId, List.of(productId)))
                .thenReturn(List.of(product));
        when(productRepository.findByTenantIdAndCategoryIdIn(tenantId, List.of(catId)))
                .thenReturn(List.of(catProduct));

        ProductBranchSetting setting = ProductBranchSetting.builder()
                .tenantId(tenantId)
                .branchId(branchId)
                .product(product)
                .isAvailable(false)
                .unavailableReason(UnavailableReason.OUT_OF_STOCK)
                .reasonDetail("Hết hàng")
                .build();

        when(productBranchSettingRepository.findByTenantIdAndBranchIdAndProductIdIn(
                eq(tenantId), eq(branchId), any(Collection.class)))
                .thenReturn(List.of(setting));

        BatchBranchAvailabilityRequest request = new BatchBranchAvailabilityRequest(
                branchId, List.of(productId), List.of(catId));

        List<BranchAvailabilityResponse> responses = productService.getBatchBranchAvailability(request);

        assertThat(responses).hasSize(2);
        BranchAvailabilityResponse resp1 = responses.stream()
                .filter(r -> r.productId().equals(productId)).findFirst().orElseThrow();
        assertThat(resp1.isAvailable()).isFalse();
        assertThat(resp1.unavailableReason()).isEqualTo(UnavailableReason.OUT_OF_STOCK);

        BranchAvailabilityResponse resp2 = responses.stream()
                .filter(r -> r.productId().equals(catProduct.getId())).findFirst().orElseThrow();
        assertThat(resp2.isAvailable()).isTrue();
    }
}
