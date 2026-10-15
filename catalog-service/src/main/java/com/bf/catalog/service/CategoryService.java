package com.bf.catalog.service;

import com.bf.catalog.dto.request.CreateCategoryRequest;
import com.bf.catalog.dto.request.UpdateCategoryRequest;
import com.bf.catalog.dto.response.CategoryResponse;
import com.bf.catalog.entity.enums.CategoryStatus;

import java.util.List;
import java.util.UUID;

public interface CategoryService {

    CategoryResponse createCategory(CreateCategoryRequest request);

    CategoryResponse getCategoryById(UUID categoryId);

    List<CategoryResponse> getCategories(CategoryStatus status);

    CategoryResponse updateCategory(UUID categoryId, UpdateCategoryRequest request);

    void deleteCategory(UUID categoryId);
}
