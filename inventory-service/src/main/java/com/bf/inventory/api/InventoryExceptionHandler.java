package com.bf.inventory.api;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BaseGlobalExceptionHandler;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class InventoryExceptionHandler extends BaseGlobalExceptionHandler {
    @ExceptionHandler(InventoryException.class)
    public ResponseEntity<ApiResponse<Void>> inventory(InventoryException e) {
        return ResponseEntity.status(e.status()).body(ApiResponse.error(e.status(),e.getMessage(),
            e.errorCode()==null?null:java.util.Map.of("errorCode",e.errorCode())));
    }
    @Override
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(DataIntegrityViolationException e) {
        return ResponseEntity.status(409).body(ApiResponse.error(409, "Inventory constraint conflict"));
    }
    @ExceptionHandler(org.springframework.dao.DataAccessResourceFailureException.class)
    public ResponseEntity<ApiResponse<Void>> unavailable(org.springframework.dao.DataAccessResourceFailureException e) {
        return ResponseEntity.status(503).body(ApiResponse.error(503,"Inventory database unavailable"));
    }
}
