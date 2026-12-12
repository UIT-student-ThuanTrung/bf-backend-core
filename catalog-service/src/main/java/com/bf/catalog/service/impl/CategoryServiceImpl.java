package com.bf.catalog.service.impl;

import com.bf.catalog.dto.request.CreateCategoryRequest;
import com.bf.catalog.dto.request.UpdateCategoryRequest;
import com.bf.catalog.dto.response.CategoryResponse;
import com.bf.catalog.entity.Category;
import com.bf.catalog.entity.enums.CategoryStatus;
import com.bf.catalog.mapper.CategoryMapper;
import com.bf.catalog.repository.CategoryRepository;
import com.bf.catalog.repository.ProductRepository;
import com.bf.catalog.service.CategoryService;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.DuplicateResourceException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
@Slf4j
@Transactional(readOnly = true)
public class CategoryServiceImpl implements CategoryService {

    private final CategoryRepository categoryRepository;
    private final ProductRepository productRepository;
    private final CategoryMapper categoryMapper;

    @Autowired(required = false)
    private CatalogCodeGenerator codeGenerator;

    @Override
    @Transactional
    public CategoryResponse createCategory(CreateCategoryRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Creating category '{}' with code '{}' for tenant '{}'",
                request.categoryName(), request.categoryCode(), tenantId);

        String normalizedCode;
        if (request.categoryCode() == null || request.categoryCode().isBlank()) {
            normalizedCode = codeGenerator != null
                    ? codeGenerator.nextUniqueCode(tenantId, "CATEGORY", "DM", 3,
                            code -> categoryRepository.existsByTenantIdAndCategoryCodeIgnoreCase(tenantId, code))
                    : "DM-" + UUID.randomUUID().toString().substring(0, 6).toUpperCase();
        } else {
            normalizedCode = request.categoryCode().trim().toUpperCase();
            if (categoryRepository.existsByTenantIdAndCategoryCodeIgnoreCase(tenantId, normalizedCode)) {
                throw new DuplicateResourceException("Category code '" + normalizedCode + "' already exists in this store");
            }
        }

        Category category = Category.builder()
                .tenantId(tenantId)
                .categoryCode(normalizedCode.toUpperCase())
                .categoryName(request.categoryName().trim())
                .description(request.description() != null ? request.description().trim() : null)
                .displayOrder(request.displayOrder() != null ? request.displayOrder() : 0)
                .status(CategoryStatus.ACTIVE)
                .build();

        Category savedCategory = categoryRepository.save(category);
        log.info("Successfully created category '{}' ({}) for tenant '{}'",
                savedCategory.getCategoryName(), savedCategory.getId(), tenantId);

        return categoryMapper.toResponse(savedCategory);
    }

    @Override
    public CategoryResponse getCategoryById(UUID categoryId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        Category category = categoryRepository.findByIdAndTenantId(categoryId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with ID: " + categoryId));

        return categoryMapper.toResponse(category);
    }

    @Override
    public List<CategoryResponse> getCategories(CategoryStatus status) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        List<Category> categories;
        if (status != null) {
            categories = categoryRepository.findAllByTenantIdAndStatusOrderByDisplayOrderAsc(tenantId, status);
        } else {
            categories = categoryRepository.findAllByTenantIdOrderByDisplayOrderAsc(tenantId);
        }

        return categoryMapper.toResponseList(categories);
    }

    @Override
    @Transactional
    public CategoryResponse updateCategory(UUID categoryId, UpdateCategoryRequest request) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Updating category '{}' for tenant '{}'", categoryId, tenantId);

        Category category = categoryRepository.findByIdAndTenantId(categoryId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with ID: " + categoryId));

        if (request.categoryCode() != null && !request.categoryCode().isBlank()) {
            String normalizedCode = request.categoryCode().trim();
            if (categoryRepository.existsByTenantIdAndCategoryCodeIgnoreCaseAndIdNot(tenantId, normalizedCode, categoryId)) {
                throw new DuplicateResourceException("Category code '" + normalizedCode + "' is already in use by another category");
            }
            category.setCategoryCode(normalizedCode.toUpperCase());
        }

        category.setCategoryName(request.categoryName().trim());
        category.setDescription(request.description() != null ? request.description().trim() : null);

        if (request.displayOrder() != null) {
            category.setDisplayOrder(request.displayOrder());
        }

        if (request.status() != null) {
            category.setStatus(request.status());
        }

        Category updatedCategory = categoryRepository.save(category);
        log.info("Successfully updated category '{}' for tenant '{}'", categoryId, tenantId);

        return categoryMapper.toResponse(updatedCategory);
    }

    @Override
    @Transactional
    public void deleteCategory(UUID categoryId) {
        UUID tenantId = TenantContextHolder.requireTenantId();
        log.info("Deleting category '{}' for tenant '{}'", categoryId, tenantId);

        Category category = categoryRepository.findByIdAndTenantId(categoryId, tenantId)
                .orElseThrow(() -> new ResourceNotFoundException("Category not found with ID: " + categoryId));

        long productCount = productRepository.countByTenantIdAndCategoryId(tenantId, categoryId);
        if (productCount > 0) {
            throw new BadRequestException("Cannot delete category containing products. Reassign or delete "
                    + productCount + " products first.");
        }

        categoryRepository.delete(category);
        log.info("Successfully deleted category '{}' for tenant '{}'", categoryId, tenantId);
    }
}
