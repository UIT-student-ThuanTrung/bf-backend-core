package com.bf.inventory.api;

import com.bf.common.dto.ApiResponse;
import com.bf.inventory.security.InventoryIdentity;
import com.bf.inventory.service.ReceiptAttachmentService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

@RestController
@RequestMapping("/api/v1")
public class ReceiptAttachmentController {
    public record Barcode(@NotBlank @Size(max=40) String barcode){}
    private final ReceiptAttachmentService files;private final com.bf.inventory.service.IngredientLookupService lookup;
    public ReceiptAttachmentController(ReceiptAttachmentService files,com.bf.inventory.service.IngredientLookupService lookup){this.files=files;this.lookup=lookup;}
    @PostMapping(value="/inventory/attachments",consumes="multipart/form-data") public ApiResponse<ReceiptAttachmentService.Attachment> upload(@AuthenticationPrincipal InventoryIdentity who,@RequestParam MultipartFile file){return ApiResponse.success(files.upload(who,file));}
    @GetMapping("/inventory/attachments/{id}") public ResponseEntity<byte[]> download(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID id){var content=files.download(who,id);return ResponseEntity.ok().contentType(MediaType.parseMediaType(content.contentType())).header("Content-Disposition","attachment; filename=\"receipt-"+id+"\"").header("Cache-Control","no-store").header("X-Content-Type-Options","nosniff").body(content.content());}
    @PutMapping("/ingredients/{id}/barcode") public ApiResponse<Void> barcode(@AuthenticationPrincipal InventoryIdentity who,@PathVariable UUID id,@Valid @RequestBody Barcode input){
        lookup.barcode(who,id,input.barcode());return ApiResponse.success(null);
    }
    @GetMapping("/ingredients/lookup") public ApiResponse<java.util.List<com.bf.inventory.api.InventoryModels.Ingredient>> lookup(@AuthenticationPrincipal InventoryIdentity who,@RequestParam String q){
        return ApiResponse.success(lookup.lookup(who,q));
    }
}
