package com.bf.catalog.controller;

import com.bf.catalog.dto.response.ProductPhotoResponse;
import com.bf.catalog.service.ProductPhotoService;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/products/photos")
@RequiredArgsConstructor
public class ProductPhotoController {
    private final ProductPhotoService photos;

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE, produces = MediaType.APPLICATION_JSON_VALUE)
    @PreAuthorize("hasRole('OWNER')")
    public ResponseEntity<ApiResponse<ProductPhotoResponse>> uploadProductPhoto(@RequestParam("file") MultipartFile file) {
        UUID id = photos.upload(TenantContextHolder.requireTenantId(), file);
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(ApiResponse.success(new ProductPhotoResponse("/api/v1/products/photos/" + id)));
    }

    @GetMapping(value = "/{photoId}", produces = MediaType.IMAGE_JPEG_VALUE)
    @PreAuthorize("hasAnyRole('OWNER','MANAGER','CASHIER','WAITER')")
    public ResponseEntity<byte[]> getProductPhoto(@PathVariable("photoId") UUID photoId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .contentType(MediaType.IMAGE_JPEG)
                .body(photos.read(TenantContextHolder.requireTenantId(), photoId));
    }
}
