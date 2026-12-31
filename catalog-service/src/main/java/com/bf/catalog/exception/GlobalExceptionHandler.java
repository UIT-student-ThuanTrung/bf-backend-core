package com.bf.catalog.exception;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BaseGlobalExceptionHandler;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;

import jakarta.persistence.EntityNotFoundException;

import lombok.extern.slf4j.Slf4j;

import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

/**
 * Controller Advice toàn cục cho catalog-service. Kế thừa toàn bộ logic xử lý ngoại lệ chuẩn hóa từ
 * BaseGlobalExceptionHandler của common-library.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler extends BaseGlobalExceptionHandler {
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> uploadTooLarge(MaxUploadSizeExceededException ex) {
        return ResponseEntity.badRequest().body(ApiResponse.error(400, "Tệp tải lên vượt giới hạn cho phép."));
    }

    @Override
    @ExceptionHandler(ResourceNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> handleResourceNotFound(ResourceNotFoundException ex) {
        log.warn("Catalog resource not visible for tenant {}", TenantContextHolder.getTenantId());
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(ApiResponse.error(404, "Resource not found"));
    }

    @ExceptionHandler(EntityNotFoundException.class)
    public ResponseEntity<ApiResponse<Void>> missingTenantRelationship(
            EntityNotFoundException failure) {
        log.warn(
                "Tenant relationship could not be resolved for tenant {}",
                TenantContextHolder.getTenantId());
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(ApiResponse.error(404, "Resource not found"));
    }
}
