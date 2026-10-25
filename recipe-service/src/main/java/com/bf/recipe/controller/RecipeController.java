package com.bf.recipe.controller;

import com.bf.recipe.dto.ApiResponse;
import com.bf.recipe.dto.MaterialDeductionDto;
import com.bf.recipe.dto.RecipeDetailDto;
import com.bf.recipe.dto.RecipeItemCommand;
import com.bf.recipe.dto.SaveProductRecipeCommand;
import com.bf.recipe.dto.SaveRecipeRequest;
import com.bf.recipe.service.RecipeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Positive;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * Controller cung cấp các REST API quản lý công thức định lượng nguyên liệu thô (BOM).
 */
@RestController
@RequestMapping("/api/v1/recipes")
@RequiredArgsConstructor
@Validated
@Tag(name = "Recipe Management", description = "Các API thiết lập, tra cứu và khấu trừ công thức định lượng nguyên liệu thô (BOM - Bill of Materials)")
public class RecipeController {

    private final RecipeService recipeService;

    @Operation(
            summary = "Thiết lập hoặc thay thế toàn bộ công thức cho món ăn",
            description = "Xác thực món ăn trong Catalog, xác thực nguyên liệu trong Inventory, quy đổi đơn vị đo lường và thay thế nguyên tử toàn bộ công thức định lượng."
    )
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Thiết lập công thức thành công"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "400", description = "Dữ liệu yêu cầu không hợp lệ hoặc số lượng <= 0"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Món ăn hoặc nguyên liệu thô không tồn tại"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "409", description = "Nguyên liệu bị trùng lặp trong cùng công thức"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "422", description = "Đơn vị đo lường không tương thích (vd: kg sang ml)"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "503", description = "Dịch vụ Catalog hoặc Inventory phụ thuộc hiện không khả dụng")
    })
    @PreAuthorize("hasAnyRole('OWNER', 'STOREKEEPER')")
    @PostMapping(value = "/products/{productId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RecipeDetailDto>> saveRecipe(
            @Parameter(description = "ID món ăn cần thiết lập công thức", required = true)
            @PathVariable("productId") UUID productId,
            @Valid @RequestBody SaveRecipeRequest request) {

        List<RecipeItemCommand> commands = request.items().stream()
                .map(item -> new RecipeItemCommand(
                        item.rawMaterialId(),
                        item.quantity(),
                        item.unit(),
                        item.customFactor()
                ))
                .toList();

        SaveProductRecipeCommand saveCommand = new SaveProductRecipeCommand(productId, commands);
        RecipeDetailDto detail = recipeService.saveOrUpdateRecipe(saveCommand);

        return ResponseEntity.ok(ApiResponse.success(detail, "Thiết lập công thức định lượng thành công"));
    }

    @Operation(
            summary = "Cập nhật thay thế toàn bộ công thức cho món ăn (Idempotent PUT)",
            description = "Phương thức PUT tương đương với POST để hỗ trợ cập nhật thay thế công thức theo chuẩn RESTful."
    )
    @PreAuthorize("hasAnyRole('OWNER', 'STOREKEEPER')")
    @PutMapping(value = "/products/{productId}", consumes = MediaType.APPLICATION_JSON_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RecipeDetailDto>> updateRecipe(
            @Parameter(description = "ID món ăn cần cập nhật công thức", required = true)
            @PathVariable("productId") UUID productId,
            @Valid @RequestBody SaveRecipeRequest request) {
        return saveRecipe(productId, request);
    }

    @Operation(
            summary = "Tra cứu chi tiết công thức định lượng của món ăn",
            description = "Trả về thông tin món ăn và danh sách chi tiết các nguyên liệu thô (định lượng bếp, đơn vị kho, hệ số quy đổi và lượng tương đương trừ kho)."
    )
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Truy vấn thành công"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Món ăn chưa có công thức định lượng")
    })
    @PreAuthorize("hasAnyRole('OWNER', 'STOREKEEPER', 'KITCHEN')")
    @GetMapping(value = "/products/{productId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<RecipeDetailDto>> getRecipeByProductId(
            @Parameter(description = "ID món ăn cần tra cứu công thức", required = true)
            @PathVariable("productId") UUID productId) {

        return recipeService.getRecipeBySellingProductId(productId)
                .map(detail -> ResponseEntity.ok(ApiResponse.success(detail)))
                .orElseGet(() -> ResponseEntity.status(HttpStatus.NOT_FOUND)
                        .body(ApiResponse.error(HttpStatus.NOT_FOUND.value(), "Món ăn chưa có công thức định lượng (ID: " + productId + ")")));
    }

    @Operation(
            summary = "Xóa toàn bộ công thức định lượng của một món ăn",
            description = "Xóa tất cả các dòng định lượng nguyên liệu thô của món ăn. Không ảnh hưởng đến các đơn hàng và phiếu trừ kho đã phát sinh trong quá khứ."
    )
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Xóa công thức thành công")
    })
    @PreAuthorize("hasRole('OWNER')")
    @DeleteMapping(value = "/products/{productId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteRecipe(
            @Parameter(description = "ID món ăn cần xóa công thức", required = true)
            @PathVariable("productId") UUID productId) {

        recipeService.deleteRecipeBySellingProductId(productId);
        return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa toàn bộ công thức định lượng của món ăn"));
    }

    @Operation(
            summary = "Xóa một nguyên liệu thành phần khỏi công thức của món ăn",
            description = "Loại bỏ một nguyên liệu thô cụ thể ra khỏi bảng định lượng của món ăn."
    )
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Xóa nguyên liệu thành phần thành công")
    })
    @PreAuthorize("hasAnyRole('OWNER', 'STOREKEEPER')")
    @DeleteMapping(value = "/products/{productId}/materials/{rawMaterialId}", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<Void>> deleteRecipeItem(
            @Parameter(description = "ID món ăn", required = true)
            @PathVariable("productId") UUID productId,
            @Parameter(description = "ID nguyên liệu cần xóa", required = true)
            @PathVariable("rawMaterialId") UUID rawMaterialId) {

        recipeService.deleteRecipeItem(productId, rawMaterialId);
        return ResponseEntity.ok(ApiResponse.success(null, "Đã xóa nguyên liệu khỏi công thức"));
    }

    @Operation(
            summary = "Tính toán trước lượng nguyên liệu cần trừ trong kho khi bán N phần món ăn",
            description = "Tính toán tổng định lượng công thức và quy đổi chính xác ra lượng trừ kho cơ sở cho từng nguyên liệu khi bán số lượng món ăn nhất định."
    )
    @ApiResponses(value = {
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "200", description = "Tính toán thành công"),
            @io.swagger.v3.oas.annotations.responses.ApiResponse(responseCode = "404", description = "Món ăn chưa có công thức định lượng")
    })
    @PreAuthorize("isAuthenticated()")
    @GetMapping(value = "/products/{productId}/deductions", produces = MediaType.APPLICATION_JSON_VALUE)
    public ResponseEntity<ApiResponse<List<MaterialDeductionDto>>> calculateDeductions(
            @Parameter(description = "ID món ăn", required = true)
            @PathVariable("productId") UUID productId,
            @Parameter(description = "Số lượng phần ăn bán ra (mặc định là 1)", example = "3.0")
            @RequestParam(name = "quantity", defaultValue = "1")
            @Positive(message = "Số lượng món ăn bán ra phải lớn hơn 0") BigDecimal quantity) {

        List<MaterialDeductionDto> deductions = recipeService.calculateDeductions(productId, quantity);
        return ResponseEntity.ok(ApiResponse.success(deductions, "Tính toán lượng trừ kho thành công"));
    }
}

