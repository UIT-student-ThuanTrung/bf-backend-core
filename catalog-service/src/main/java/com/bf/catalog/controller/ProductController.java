package com.bf.catalog.controller;

import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.ProductStatusUpdateRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.response.ApiResponse;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.service.ProductService;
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
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Product Management", description = "Các API quản lý thực đơn món ăn, Topping và cấu hình tùy chọn (US-05)")
public class ProductController {

    private final ProductService productService;

    @Operation(summary = "Tạo mới món ăn hoặc Topping", description = "Tạo món ăn mới với giá niêm yết, đơn vị tính và cấu hình tùy chọn (Size, Đường, Đá, Topping) dạng JSONB.")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> createProduct(
            @Parameter(description = "ID gian hàng (do API Gateway trích xuất từ JWT và làm giàu header)", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Valid @RequestBody CreateProductRequest request) {

        ProductResponse response = productService.createProduct(tenantId, request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Product created successfully"));
    }

    @Operation(summary = "Lấy danh sách món ăn theo bộ lọc", description = "Lấy danh sách món ăn của quán. Hỗ trợ lọc theo danh mục, lọc riêng Topping, hoặc theo trạng thái kinh doanh.")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<ProductResponse>>> getProducts(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "Lọc theo ID danh mục")
            @RequestParam(value = "categoryId", required = false) UUID categoryId,
            @Parameter(description = "Lọc riêng món Topping (true) hoặc món chính (false)")
            @RequestParam(value = "isTopping", required = false) Boolean isTopping,
            @Parameter(description = "Lọc theo trạng thái kinh doanh (ACTIVE, OUT_OF_STOCK, INACTIVE)")
            @RequestParam(value = "status", required = false) ProductStatus status) {

        List<ProductResponse> response = productService.getProducts(tenantId, categoryId, isTopping, status);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Lấy chi tiết món ăn theo ID", description = "Trả về thông tin chi tiết của món ăn bao gồm đầy đủ cấu hình tùy chọn optionsConfig.")
    @GetMapping(value = "/{id:[0-9a-fA-F\\-]{36}}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> getProductById(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "ID món ăn (UUID)", required = true)
            @PathVariable("id") UUID id) {

        ProductResponse response = productService.getProductById(tenantId, id);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Cập nhật thông tin món ăn", description = "Cập nhật tên, mã, giá, đơn vị tính, hình ảnh và cấu hình optionsConfig.")
    @PutMapping(value = "/{id:[0-9a-fA-F\\-]{36}}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> updateProduct(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "ID món ăn cần cập nhật", required = true)
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateProductRequest request) {

        ProductResponse response = productService.updateProduct(tenantId, id, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Product updated successfully"));
    }

    @Operation(summary = "Cập nhật nhanh trạng thái kinh doanh", description = "Dành cho nhân viên thu ngân hoặc Bếp/Bar chuyển đổi nhanh trạng thái món (ACTIVE, OUT_OF_STOCK, INACTIVE).")
    @PatchMapping(value = "/{id:[0-9a-fA-F\\-]{36}}/status", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> updateProductStatus(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "ID món ăn cần cập nhật trạng thái", required = true)
            @PathVariable("id") UUID id,
            @Valid @RequestBody ProductStatusUpdateRequest request) {

        ProductResponse response = productService.updateProductStatus(tenantId, id, request.status());
        return ResponseEntity.ok(ApiResponse.success(response, "Product status updated successfully"));
    }

    @Operation(summary = "Xóa món ăn", description = "Xóa món ăn khỏi thực đơn quán. Nếu món là Topping đang được gắn trong món chính khác, hệ thống sẽ chặn không cho xóa.")
    @DeleteMapping(value = "/{id:[0-9a-fA-F\\-]{36}}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteProduct(
            @Parameter(description = "ID gian hàng", required = true)
            @RequestHeader("X-Tenant-Id") UUID tenantId,
            @Parameter(description = "ID món ăn cần xóa", required = true)
            @PathVariable("id") UUID id) {

        productService.deleteProduct(tenantId, id);
        return ResponseEntity.ok(ApiResponse.success(null, "Product deleted successfully"));
    }

    @Operation(summary = "Legacy endpoint for contract test compatibility", hidden = true)
    @GetMapping(value = "/{id:\\d+}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ProductResponse> getLegacyProductById(
            @Parameter(description = "ID của món ăn (số nguyên cũ)", required = true)
            @PathVariable("id") Long id) {

        ProductResponse product = productService.getProductById(id);
        return ResponseEntity.ok(product);
    }
}
