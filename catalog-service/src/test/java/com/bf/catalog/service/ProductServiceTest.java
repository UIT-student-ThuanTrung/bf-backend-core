package com.bf.catalog.service;

import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.request.VariantRequest;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.OptionItem;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductVariant;
import com.bf.catalog.entity.enums.CategoryStatus;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.mapper.ProductMapper;
import com.bf.catalog.repository.CategoryRepository;
import com.bf.catalog.repository.OptionItemRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.repository.ProductVariantRepository;
import com.bf.catalog.service.impl.ProductServiceImpl;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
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
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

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

    @Spy
    private ProductMapper productMapper = Mappers.getMapper(ProductMapper.class);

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
        TenantContextHolder.setTenantId(tenantId);
        categoryId = UUID.randomUUID();
        productId = UUID.randomUUID();
        toppingId = UUID.randomUUID();

        category = Category.builder()
                .id(categoryId)
                .tenantId(tenantId)
                .categoryCode("DM-TRASUA")
                .categoryName("Trà Sữa")
                .status(CategoryStatus.ACTIVE)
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
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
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
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("Create product: success with custom variants")
    void createProduct_withVariants_success() {
        List<VariantRequest> variants = List.of(
                new VariantRequest("M", "Size Vừa (M)", new BigDecimal("35000.0"), 0),
                new VariantRequest("L", "Size Lớn (L)", new BigDecimal("41000.0"), 1)
        );

        CreateProductRequest request = new CreateProductRequest(
                categoryId, "SP-TRASUATAC", "Trà sữa Tắc",
                new BigDecimal("35000.0"), "Ly",
                "https://cdn.example.com/images/tra-sua-tac.jpg",
                variants, false
        );

        when(productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, "SP-TRASUATAC"))
                .thenReturn(false);
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.of(category));
        when(productRepository.save(any(Product.class)))
                .thenReturn(product);

        ProductVariant variantM = ProductVariant.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .product(product)
                .sizeCode("M")
                .sizeName("Size Vừa (M)")
                .basePrice(new BigDecimal("35000.0"))
                .sortOrder(0)
                .isActive(true)
                .build();

        ProductVariant variantL = ProductVariant.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .product(product)
                .sizeCode("L")
                .sizeName("Size Lớn (L)")
                .basePrice(new BigDecimal("41000.0"))
                .sortOrder(1)
                .isActive(true)
                .build();

        when(productVariantRepository.findByProductIdAndSizeCode(productId, "M")).thenReturn(Optional.empty());
        when(productVariantRepository.findByProductIdAndSizeCode(productId, "L")).thenReturn(Optional.empty());
        when(productVariantRepository.save(any(ProductVariant.class)))
                .thenReturn(variantM)
                .thenReturn(variantL);

        ProductResponse response = productService.createProduct(request);

        assertThat(response).isNotNull();
        assertThat(response.productCode()).isEqualTo("SP-TRASUATAC");
        assertThat(response.productName()).isEqualTo("Trà sữa Tắc");
        assertThat(response.categoryId()).isEqualTo(categoryId);
        assertThat(response.categoryName()).isEqualTo("Trà Sữa");
        assertThat(response.variants()).hasSize(2);
        verify(productRepository).save(any(Product.class));
        verify(productVariantRepository, times(2)).save(any(ProductVariant.class));
    }

    @Test
    @DisplayName("Create product: success without variants creates DEFAULT variant")
    void createProduct_withoutVariants_createsDefaultVariant() {
        CreateProductRequest request = new CreateProductRequest(
                categoryId, "SP-TRASUATAC", "Trà sữa Tắc",
                new BigDecimal("35000.0"), "Ly",
                "https://cdn.example.com/images/tra-sua-tac.jpg",
                null, false
        );

        when(productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, "SP-TRASUATAC"))
                .thenReturn(false);
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.of(category));
        when(productRepository.save(any(Product.class)))
                .thenReturn(product);

        ProductVariant defaultVariant = ProductVariant.builder()
                .id(UUID.randomUUID())
                .tenantId(tenantId)
                .product(product)
                .sizeCode("DEFAULT")
                .sizeName("Tiêu chuẩn")
                .basePrice(new BigDecimal("35000.0"))
                .sortOrder(0)
                .isActive(true)
                .build();

        when(productVariantRepository.findByProductIdAndSizeCode(productId, "DEFAULT")).thenReturn(Optional.empty());
        when(productVariantRepository.save(any(ProductVariant.class))).thenReturn(defaultVariant);

        ProductResponse response = productService.createProduct(request);

        assertThat(response).isNotNull();
        assertThat(response.variants()).hasSize(1);
        assertThat(response.variants().get(0).sizeCode()).isEqualTo("DEFAULT");
        verify(productVariantRepository).save(any(ProductVariant.class));
    }

    @Test
    @DisplayName("Create product: throws DuplicateResourceException when product code already exists in store")
    void createProduct_duplicateCode_throwsException() {
        CreateProductRequest request = new CreateProductRequest(
                categoryId, "SP-TRASUATAC", "Trà sữa Tắc",
                new BigDecimal("35000.0"), "Ly", null, null, false
        );

        when(productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, "SP-TRASUATAC"))
                .thenReturn(true);

        assertThatThrownBy(() -> productService.createProduct(request))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("already exists in this store");

        verify(productRepository, never()).save(any(Product.class));
    }

    @Test
    @DisplayName("Create product: throws ResourceNotFoundException when category does not exist")
    void createProduct_categoryNotFound_throwsException() {
        CreateProductRequest request = new CreateProductRequest(
                categoryId, "SP-TRASUATAC", "Trà sữa Tắc",
                new BigDecimal("35000.0"), "Ly", null, null, false
        );

        when(productRepository.existsByTenantIdAndProductCodeIgnoreCase(tenantId, "SP-TRASUATAC"))
                .thenReturn(false);
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> productService.createProduct(request))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Category not found with ID");
    }

    @Test
    @DisplayName("Get product by ID: success")
    void getProductById_success() {
        when(productRepository.findByIdAndTenantId(productId, tenantId))
                .thenReturn(Optional.of(product));
        when(productVariantRepository.findByProductIdOrderBySortOrderAsc(productId))
                .thenReturn(List.of(ProductVariant.builder()
                        .id(UUID.randomUUID())
                        .sizeCode("DEFAULT")
                        .sizeName("Tiêu chuẩn")
                        .basePrice(new BigDecimal("35000.0"))
                        .build()));

        ProductResponse response = productService.getProductById(productId);

        assertThat(response).isNotNull();
        assertThat(response.id()).isEqualTo(productId);
        assertThat(response.productName()).isEqualTo("Trà sữa Tắc");
        assertThat(response.variants()).hasSize(1);
    }

    @Test
    @DisplayName("Get products: returns list matching specification")
    @SuppressWarnings("unchecked")
    void getProducts_success() {
        when(productRepository.findAll(any(Specification.class)))
                .thenReturn(List.of(product));
        when(productVariantRepository.findByProductIdInOrderBySortOrderAsc(List.of(productId)))
                .thenReturn(List.of(ProductVariant.builder()
                        .product(product)
                        .sizeCode("DEFAULT")
                        .sizeName("Tiêu chuẩn")
                        .basePrice(new BigDecimal("35000.0"))
                        .build()));

        List<ProductResponse> responses = productService.getProducts(categoryId, false, ProductStatus.ACTIVE);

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

        ProductResponse response = productService.updateProduct(productId, request);

        assertThat(response).isNotNull();
        verify(productRepository).save(any(Product.class));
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

        verify(productRepository).delete(product);
    }
}
