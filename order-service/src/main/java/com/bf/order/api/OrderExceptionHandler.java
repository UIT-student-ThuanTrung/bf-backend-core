package com.bf.order.api;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BaseGlobalExceptionHandler;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

@RestControllerAdvice
public class OrderExceptionHandler extends BaseGlobalExceptionHandler {
    @ExceptionHandler(com.bf.order.domain.OrderFailure.class)
    ResponseEntity<ApiResponse<Void>> business(com.bf.order.domain.OrderFailure ex) {
        return ResponseEntity.status(ex.status()).body(ApiResponse.error(ex.status(), "Order request rejected", Map.of("errorCode", ex.code())));
    }
    @Override
    @ExceptionHandler(org.springframework.web.bind.MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationExceptions(org.springframework.web.bind.MethodArgumentNotValidException ex) {
        return invalid();
    }
    @Override
    @ExceptionHandler(org.springframework.web.bind.MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingRequestHeader(org.springframework.web.bind.MissingRequestHeaderException ex) {
        return invalid();
    }
    @Override
    @ExceptionHandler(org.springframework.http.converter.HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadable(org.springframework.http.converter.HttpMessageNotReadableException ex) {
        return invalid();
    }
    @Override
    @ExceptionHandler(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(org.springframework.web.method.annotation.MethodArgumentTypeMismatchException ex) {
        return invalid();
    }
    private ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest().body(ApiResponse.error(400, "Invalid request", Map.of("errorCode", "INVALID_REQUEST")));
    }
    @ExceptionHandler(org.springframework.dao.DataAccessException.class)
    ResponseEntity<ApiResponse<Void>> persistence(org.springframework.dao.DataAccessException ex) {
        org.slf4j.LoggerFactory.getLogger(OrderExceptionHandler.class).error("Persistence error: {}", ex.getMessage(), ex);
        return ResponseEntity.status(503).body(ApiResponse.error(503, "Order persistence unavailable", Map.of("errorCode", "PERSISTENCE_UNAVAILABLE")));
    }
    @Override
    @ExceptionHandler(org.springframework.dao.DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(org.springframework.dao.DataIntegrityViolationException ex) {
        return persistence(ex);
    }
    @ExceptionHandler(OrderResourceAccess.OrderResourceMissing.class)
    ResponseEntity<ApiResponse<Void>> missing() {
        return ResponseEntity.status(404).body(ApiResponse.error(404, "Resource not found", Map.of("errorCode", "RESOURCE_NOT_FOUND")));
    }
}
