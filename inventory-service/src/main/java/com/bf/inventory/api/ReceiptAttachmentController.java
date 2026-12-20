package com.bf.inventory.api;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.api.InventoryModels.Ingredient;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.IngredientLookupService;
import com.bf.inventory.service.IngredientLookupService.UsageIngredient;
import com.bf.inventory.service.ReceiptAttachmentService;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.headers.Header;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.List;
import java.util.UUID;

@RestController
@RequestMapping("/api/v1")
public class ReceiptAttachmentController {
    public record Barcode(@NotBlank @Size(max = 40) String barcode) {}

    private final ReceiptAttachmentService files;
    private final IngredientLookupService lookup;

    public ReceiptAttachmentController(
            ReceiptAttachmentService files, IngredientLookupService lookup) {
        this.files = files;
        this.lookup = lookup;
    }

    @Operation(requestBody = @io.swagger.v3.oas.annotations.parameters.RequestBody(required = true))
    @PostMapping(value = "/inventory/attachments", consumes = "multipart/form-data")
    public ApiResponse<ReceiptAttachmentService.Attachment> upload(
            @AuthenticationPrincipal InventoryIdentity who,
            @RequestParam(name = "file", required = true) MultipartFile file) {
        return ApiResponse.success(files.upload(who, file));
    }

    @io.swagger.v3.oas.annotations.responses.ApiResponse(
            responseCode = "200",
            description = "Private receipt image bytes",
            content = {
                @Content(
                        mediaType = "image/png",
                        schema = @Schema(type = "string", format = "binary")),
                @Content(
                        mediaType = "image/jpeg",
                        schema = @Schema(type = "string", format = "binary"))
            },
            headers = {
                @Header(name = "Cache-Control", schema = @Schema(type = "string")),
                @Header(name = "X-Content-Type-Options", schema = @Schema(type = "string")),
                @Header(name = "Content-Disposition", schema = @Schema(type = "string"))
            })
    @GetMapping("/inventory/attachments/{id}")
    public ResponseEntity<byte[]> download(
            @AuthenticationPrincipal InventoryIdentity who, @PathVariable UUID id) {
        var content = files.download(who, id);
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType(content.contentType()))
                .header("Content-Disposition", "attachment; filename=\"receipt-" + id + "\"")
                .header("Cache-Control", "no-store")
                .header("X-Content-Type-Options", "nosniff")
                .body(content.content());
    }

    @PutMapping("/ingredients/{id}/barcode")
    public ApiResponse<Void> barcode(
            @AuthenticationPrincipal InventoryIdentity who,
            @PathVariable UUID id,
            @Valid @RequestBody Barcode input) {
        lookup.barcode(who, id, input.barcode());
        return ApiResponse.success(null);
    }

    @GetMapping("/ingredients/pos-usage")
    @Operation(summary = "US-29 Active ingredient codes, names and units for recording actual usage")
    public ApiResponse<List<UsageIngredient>> usage(
            @AuthenticationPrincipal InventoryIdentity who, @RequestParam String q) {
        return ApiResponse.success(lookup.usage(who, q));
    }

    @GetMapping("/ingredients/lookup")
    public ApiResponse<List<Ingredient>> lookup(
            @AuthenticationPrincipal InventoryIdentity who, @RequestParam String q) {
        return ApiResponse.success(lookup.lookup(who, q));
    }
}
