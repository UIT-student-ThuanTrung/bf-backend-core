package com.bf.catalog.controller;

import com.bf.catalog.dto.request.CreateCategoryRequest;
import com.bf.catalog.dto.request.UpdateCategoryRequest;
import com.bf.catalog.dto.response.ApiResponse;
import com.bf.catalog.dto.response.CategoryResponse;
import com.bf.catalog.entity.enums.CategoryStatus;
import com.bf.catalog.service.CategoryService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/categories")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Category Management", description = "Các API quản lý danh mục món ăn (Category)")
public class CategoryController {

    private final CategoryService categoryService;

    @Operation(summary = "Tạo mới danh mục món ăn", description = "Tạo danh mục mới cho quán ăn. Mã danh mục phải là duy nhất trong cùng một gian hàng.")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<CategoryResponse>> createCategory(
            @Parameter(description = "ID gian hàng (do API Gateway trích xuất từ JWT và làm giàu header)", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Valid @RequestBody CreateCategoryRequest request) {

        CategoryResponse response = categoryService.createCategory(tenantId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Category created successfully"));
    }

    @Operation(summary = "Lấy danh sách danh mục của quán", description = "Lấy tất cả danh mục sắp xếp theo thứ tự hiển thị (displayOrder). Có thể lọc theo trạng thái ACTIVE / INACTIVE.")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<CategoryResponse>>> getCategories(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "Lọc theo trạng thái danh mục (ACTIVE, INACTIVE)")
            @RequestParam(value = "status", required = false) CategoryStatus status) {

        List<CategoryResponse> response = categoryService.getCategories(tenantId, status);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Lấy thông tin chi tiết danh mục theo ID")
    @GetMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<CategoryResponse>> getCategoryById(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "ID danh mục cần tra cứu", required = true)
            @PathVariable("id") UUID id) {

        CategoryResponse response = categoryService.getCategoryById(tenantId, id);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Cập nhật danh mục món ăn", description = "Cập nhật tên, mã, mô tả, thứ tự hiển thị hoặc trạng thái của danh mục.")
    @PutMapping(value = "/{id}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<CategoryResponse>> updateCategory(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "ID danh mục cần cập nhật", required = true)
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateCategoryRequest request) {

        CategoryResponse response = categoryService.updateCategory(tenantId, id, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Category updated successfully"));
    }

    @Operation(summary = "Xóa danh mục món ăn", description = "Xóa danh mục khỏi quán. Hệ thống sẽ chặn không cho xóa nếu danh mục đang chứa món ăn.")
    @DeleteMapping(value = "/{id}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteCategory(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "ID danh mục cần xóa", required = true)
            @PathVariable("id") UUID id) {

        categoryService.deleteCategory(tenantId, id);
        return ResponseEntity.ok(ApiResponse.success(null, "Category deleted successfully"));
    }
}
