package com.bf.inventory.api;

import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataAccessResourceFailureException;
import java.util.Map;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BaseGlobalExceptionHandler;

import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
@Slf4j
public class InventoryExceptionHandler extends BaseGlobalExceptionHandler {
    @ExceptionHandler(InventoryException.class)
    public ResponseEntity<ApiResponse<Void>> inventory(InventoryException e) {
        if (e.status() == 404 || e.status() == 403) {
            log.warn("Inventory resource not visible in current scope, status={}", e.status());
        }
        return ResponseEntity.status(e.status())
                .body(
                        ApiResponse.error(
                                e.status(),
                                e.getMessage(),
                                e.errorCode() == null
                                        ? null
                                        : Map.of("errorCode", e.errorCode())));
    }

    @Override
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(
            DataIntegrityViolationException e) {
        return ResponseEntity.status(409)
                .body(ApiResponse.error(409, "Inventory constraint conflict"));
    }

    @ExceptionHandler(DataAccessResourceFailureException.class)
    public ResponseEntity<ApiResponse<Void>> unavailable(
            DataAccessResourceFailureException e) {
        return ResponseEntity.status(503)
                .body(ApiResponse.error(503, "Inventory database unavailable"));
    }
}
