package com.bf.catalog.service;

import com.bf.catalog.dto.request.CreateCategoryRequest;
import com.bf.catalog.dto.request.UpdateCategoryRequest;
import com.bf.catalog.dto.response.CategoryResponse;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.enums.CategoryStatus;
import com.bf.catalog.mapper.CategoryMapper;
import com.bf.catalog.repository.CategoryRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.service.impl.CategoryServiceImpl;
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

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class CategoryServiceTest {

    @Mock
    private CategoryRepository categoryRepository;

    @Mock
    private ProductRepository productRepository;

    @Spy
    private CategoryMapper categoryMapper = Mappers.getMapper(CategoryMapper.class);

    @InjectMocks
    private CategoryServiceImpl categoryService;

    private UUID tenantId;
    private UUID categoryId;
    private Category category;

    @BeforeEach
    void setUp() {
        tenantId = UUID.randomUUID();
        TenantContextHolder.setTenantId(tenantId);
        categoryId = UUID.randomUUID();
        category = Category.builder()
                .id(categoryId)
                .tenantId(tenantId)
                .categoryCode("DM-TRASUA")
                .categoryName("Trà Sữa")
                .description("Trà sữa thơm ngon")
                .displayOrder(1)
                .status(CategoryStatus.ACTIVE)
                .createdAt(Instant.now())
                .updatedAt(Instant.now())
                .build();
    }

    @AfterEach
    void tearDown() {
        TenantContextHolder.clear();
    }

    @Test
    @DisplayName("Create category: success when category code is unique in store")
    void createCategory_success() {
        CreateCategoryRequest request = new CreateCategoryRequest(
                "DM-TRASUA", "Trà Sữa", "Trà sữa thơm ngon", 1
        );

        when(categoryRepository.existsByTenantIdAndCategoryCodeIgnoreCase(tenantId, "DM-TRASUA"))
                .thenReturn(false);
        when(categoryRepository.save(any(Category.class)))
                .thenReturn(category);

        CategoryResponse response = categoryService.createCategory(request);

        assertThat(response).isNotNull();
        assertThat(response.categoryCode()).isEqualTo("DM-TRASUA");
        assertThat(response.categoryName()).isEqualTo("Trà Sữa");
        verify(categoryRepository).save(any(Category.class));
    }

    @Test
    @DisplayName("Create category: throws DuplicateResourceException when code already exists in store")
    void createCategory_duplicateCode_throwsException() {
        CreateCategoryRequest request = new CreateCategoryRequest(
                "DM-TRASUA", "Trà Sữa", "Trà sữa thơm ngon", 1
        );

        when(categoryRepository.existsByTenantIdAndCategoryCodeIgnoreCase(tenantId, "DM-TRASUA"))
                .thenReturn(true);

        assertThatThrownBy(() -> categoryService.createCategory(request))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("already exists in this store");

        verify(categoryRepository, never()).save(any(Category.class));
    }

    @Test
    @DisplayName("Get category by ID: success when category exists")
    void getCategoryById_success() {
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.of(category));

        CategoryResponse response = categoryService.getCategoryById(categoryId);

        assertThat(response).isNotNull();
        assertThat(response.id()).isEqualTo(categoryId);
        assertThat(response.categoryName()).isEqualTo("Trà Sữa");
    }

    @Test
    @DisplayName("Get category by ID: throws ResourceNotFoundException when category not found")
    void getCategoryById_notFound_throwsException() {
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.empty());

        assertThatThrownBy(() -> categoryService.getCategoryById(categoryId))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Category not found with ID");
    }

    @Test
    @DisplayName("Get all categories: returns ordered list")
    void getCategories_all_success() {
        when(categoryRepository.findAllByTenantIdOrderByDisplayOrderAsc(tenantId))
                .thenReturn(List.of(category));

        List<CategoryResponse> responses = categoryService.getCategories(null);

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).categoryName()).isEqualTo("Trà Sữa");
    }

    @Test
    @DisplayName("Get categories with status filter: returns matching categories")
    void getCategories_withStatus_success() {
        when(categoryRepository.findAllByTenantIdAndStatusOrderByDisplayOrderAsc(tenantId, CategoryStatus.ACTIVE))
                .thenReturn(List.of(category));

        List<CategoryResponse> responses = categoryService.getCategories(CategoryStatus.ACTIVE);

        assertThat(responses).hasSize(1);
        assertThat(responses.get(0).status()).isEqualTo(CategoryStatus.ACTIVE);
    }

    @Test
    @DisplayName("Update category: success when updating name and categoryCode without collision")
    void updateCategory_success() {
        UpdateCategoryRequest request = new UpdateCategoryRequest(
                "DM-TRASUAMOI", "Trà Sữa Mới", "Mô tả mới", 2, CategoryStatus.ACTIVE
        );

        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.of(category));
        when(categoryRepository.existsByTenantIdAndCategoryCodeIgnoreCaseAndIdNot(tenantId, "DM-TRASUAMOI", categoryId))
                .thenReturn(false);
        when(categoryRepository.save(any(Category.class)))
                .thenReturn(category);

        CategoryResponse response = categoryService.updateCategory(categoryId, request);

        assertThat(response).isNotNull();
        verify(categoryRepository).save(any(Category.class));
    }

    @Test
    @DisplayName("Update category: throws DuplicateResourceException when new categoryCode collides with another category")
    void updateCategory_duplicateCode_throwsException() {
        UpdateCategoryRequest request = new UpdateCategoryRequest(
                "DM-CAPHE", "Trà Sữa Đổi Tên", "Mô tả", 1, CategoryStatus.ACTIVE
        );

        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.of(category));
        when(categoryRepository.existsByTenantIdAndCategoryCodeIgnoreCaseAndIdNot(tenantId, "DM-CAPHE", categoryId))
                .thenReturn(true);

        assertThatThrownBy(() -> categoryService.updateCategory(categoryId, request))
                .isInstanceOf(DuplicateResourceException.class)
                .hasMessageContaining("already in use by another category");

        verify(categoryRepository, never()).save(any(Category.class));
    }

    @Test
    @DisplayName("Delete category: throws BadRequestException when category still contains products")
    void deleteCategory_withProducts_throwsException() {
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.of(category));
        when(productRepository.countByTenantIdAndCategoryId(tenantId, categoryId))
                .thenReturn(3L);

        assertThatThrownBy(() -> categoryService.deleteCategory(categoryId))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("Cannot delete category containing products. Reassign or delete 3 products first.");

        verify(categoryRepository, never()).delete(any(Category.class));
    }

    @Test
    @DisplayName("Delete category: successfully deletes category when it contains zero products")
    void deleteCategory_empty_success() {
        when(categoryRepository.findByIdAndTenantId(categoryId, tenantId))
                .thenReturn(Optional.of(category));
        when(productRepository.countByTenantIdAndCategoryId(tenantId, categoryId))
                .thenReturn(0L);

        categoryService.deleteCategory(categoryId);

        verify(categoryRepository).delete(category);
    }
}
