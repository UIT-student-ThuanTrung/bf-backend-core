package com.bf.catalog.controller;

import com.bf.catalog.dto.request.CreateProductRequest;
import com.bf.catalog.dto.request.ProductStatusUpdateRequest;
import com.bf.catalog.dto.request.UpdateBranchAvailabilityRequest;
import com.bf.catalog.dto.request.UpdateProductRequest;
import com.bf.catalog.dto.response.BranchAvailabilityResponse;
import com.bf.catalog.dto.response.ProductAvailabilityLogResponse;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.service.ProductService;
import com.bf.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1/products")
@RequiredArgsConstructor
@Slf4j
@Tag(name = "Product Management",
            description = "Các API quản lý thực đơn món ăn, Topping và cấu hình tùy chọn (US-05, US-12)")
public class ProductController {

    private final ProductService productService;

    @Operation(summary = "Tạo mới món ăn hoặc Topping",
            description = "Tạo món ăn mới với giá niêm yết, đơn vị tính và cấu hình tùy chọn dạng JSONB.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PostMapping(consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> createProduct(
            @Valid @RequestBody CreateProductRequest request) {

        ProductResponse response = productService.createProduct(request);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.created(response, "Product created successfully"));
    }

    @Operation(summary = "Lấy danh sách món ăn theo bộ lọc",
            description = "Lấy danh sách món ăn của quán. Hỗ trợ lọc theo danh mục, lọc riêng"
                    + " Topping, hoặc theo trạng thái kinh doanh, kèm chi nhánh để nhận trạng thái khả dụng.")
    @GetMapping(produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<ProductResponse>>> getProducts(
            @Parameter(description = "Lọc theo ID danh mục")
            @RequestParam(value = "categoryId", required = false) UUID categoryId,
            @Parameter(description = "Lọc riêng món Topping (true) hoặc món chính (false)")
            @RequestParam(value = "isTopping", required = false) Boolean isTopping,
            @Parameter(description = "Lọc theo trạng thái kinh doanh (ACTIVE, OUT_OF_STOCK, INACTIVE)")
            @RequestParam(value = "status", required = false) ProductStatus status,
            @Parameter(description = "ID chi nhánh để lấy trạng thái khả dụng tương ứng")
            @RequestParam(value = "branchId", required = false) UUID branchId) {

        List<ProductResponse> response = productService.getProducts(categoryId, isTopping, status, branchId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Lấy chi tiết món ăn theo ID",
            description = "Trả về thông tin chi tiết của món ăn bao gồm danh sách biến thể variants.")
    @GetMapping(value = "/{id:[0-9a-fA-F\\-]{36}}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> getProductById(
            @Parameter(description = "ID món ăn (UUID)", required = true)
            @PathVariable("id") UUID id) {

        ProductResponse response = productService.getProductById(id);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Cập nhật thông tin món ăn",
            description = "Cập nhật tên, mã, giá, đơn vị tính, hình ảnh và danh sách biến thể variants.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER')")
    @PutMapping(value = "/{id:[0-9a-fA-F\\-]{36}}",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> updateProduct(
            @Parameter(description = "ID món ăn cần cập nhật", required = true)
            @PathVariable("id") UUID id,
            @Valid @RequestBody UpdateProductRequest request) {

        ProductResponse response = productService.updateProduct(id, request);
        return ResponseEntity.ok(ApiResponse.success(response, "Product updated successfully"));
    }

    @Operation(summary = "Cập nhật nhanh trạng thái kinh doanh",
            description = "Dành cho nhân viên thu ngân hoặc Bếp/Bar chuyển đổi nhanh trạng thái món (ACTIVE, OUT_OF_STOCK, INACTIVE).")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    @PatchMapping(value = "/{id:[0-9a-fA-F\\-]{36}}/status",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<ProductResponse>> updateProductStatus(
            @Parameter(description = "ID món ăn cần cập nhật trạng thái", required = true)
            @PathVariable("id") UUID id,
            @Valid @RequestBody ProductStatusUpdateRequest request) {

        ProductResponse response = productService.updateProductStatus(id, request.status());
        return ResponseEntity.ok(ApiResponse.success(response, "Product status updated successfully"));
    }

    @Operation(summary = "Cập nhật trạng thái khả dụng của món theo chi nhánh (US-12)",
            description = "Dành cho Bếp/Bar (KDS), Thu ngân (POS) hoặc Quản lý cập nhật trạng thái"
                    + " tạm hết / mở lại món cho một chi nhánh cụ thể.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'CASHIER', 'KITCHEN')")
    @PatchMapping(value = "/{id:[0-9a-fA-F\\-]{36}}/branch-availability",
            consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<BranchAvailabilityResponse>> updateBranchAvailability(
            @Parameter(description = "ID món ăn", required = true)
            @PathVariable("id") UUID id,
            @RequestHeader(value = "X-User-Id", required = false) UUID actorId,
            @Valid @RequestBody UpdateBranchAvailabilityRequest request) {

        BranchAvailabilityResponse response = productService.updateBranchAvailability(id, request, actorId);
        return ResponseEntity.ok(ApiResponse.success(response, "Cập nhật trạng thái món theo chi nhánh thành công"));
    }

    @Operation(summary = "Tra cứu trạng thái khả dụng của món tại chi nhánh",
            description = "Trả về cờ isAvailable, lý do tạm hết và thời điểm mở lại dự kiến.")
    @GetMapping(value = "/{id:[0-9a-fA-F\\-]{36}}/branch-availability", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<BranchAvailabilityResponse>> getBranchAvailability(
            @Parameter(description = "ID món ăn", required = true)
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {

        BranchAvailabilityResponse response = productService.getBranchAvailability(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Lấy lịch sử thay đổi trạng thái khả dụng của món",
            description = "Tra cứu lịch sử kiểm toán các lần báo tạm hết hoặc mở lại món ăn.")
    @PreAuthorize("hasAnyRole('OWNER', 'MANAGER', 'KITCHEN')")
    @GetMapping(value = "/{id:[0-9a-fA-F\\-]{36}}/availability-logs", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<ProductAvailabilityLogResponse>>> getAvailabilityLogs(
            @Parameter(description = "ID món ăn", required = true)
            @PathVariable("id") UUID id,
            @RequestParam(value = "branchId", required = false) UUID branchId) {

        List<ProductAvailabilityLogResponse> response = productService.getAvailabilityLogs(id, branchId);
        return ResponseEntity.ok(ApiResponse.success(response));
    }

    @Operation(summary = "Xóa món ăn",
            description = "Ngừng kinh doanh món ăn và giữ lịch sử. Nếu món là Topping đang được gắn"
                    + " trong món chính khác, hệ thống sẽ chặn không cho xóa.")
    @PreAuthorize("hasRole('OWNER')")
    @DeleteMapping(value = "/{id:[0-9a-fA-F\\-]{36}}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteProduct(
            @Parameter(description = "ID món ăn cần xóa", required = true)
            @PathVariable("id") UUID id) {

        productService.deleteProduct(id);
        return ResponseEntity.ok(ApiResponse.success(null, "Đã ngừng kinh doanh món ăn"));
    }
}
