package com.bf.order.api;

import java.util.Map;
import java.time.Instant;
import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BaseGlobalExceptionHandler;
import com.bf.order.domain.OrderFailure;
import com.bf.order.persistence.OrderShiftSeal;

import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestControllerAdvice
public class OrderExceptionHandler extends BaseGlobalExceptionHandler {
    @ExceptionHandler(OrderShiftSeal.PendingOrders.class)
    ResponseEntity<ApiResponse<OrderShiftSeal.Blockers>> pending(OrderShiftSeal.PendingOrders ex) {
        return ResponseEntity.status(409).body(new ApiResponse<>(
                false, 409, "Shift orders pending", ex.details(),
                Map.of("code", ex.code()), Instant.now()));
    }

    @ExceptionHandler(OrderFailure.class)
    ResponseEntity<ApiResponse<Void>> business(OrderFailure ex) {
        if (ex.status() == 403 || ex.status() == 404) {
            LoggerFactory.getLogger(OrderExceptionHandler.class)
                    .warn("Order resource not visible in current scope, status={}", ex.status());
        }
        return ResponseEntity.status(ex.status())
                .body(
                        ApiResponse.error(
                                ex.status(),
                                "Order request rejected",
                                Map.of("errorCode", ex.code())));
    }

    @Override
    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<ApiResponse<Void>> handleValidationExceptions(
            MethodArgumentNotValidException ex) {
        return invalid();
    }

    @Override
    @ExceptionHandler(MissingRequestHeaderException.class)
    public ResponseEntity<ApiResponse<Void>> handleMissingRequestHeader(
            MissingRequestHeaderException ex) {
        return invalid();
    }

    @Override
    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadable(
            HttpMessageNotReadableException ex) {
        return invalid();
    }

    @Override
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<ApiResponse<Void>> handleTypeMismatch(
            MethodArgumentTypeMismatchException ex) {
        return invalid();
    }

    private ResponseEntity<ApiResponse<Void>> invalid() {
        return ResponseEntity.badRequest()
                .body(
                        ApiResponse.error(
                                400, "Invalid request", Map.of("errorCode", "INVALID_REQUEST")));
    }

    @ExceptionHandler(DataAccessException.class)
    ResponseEntity<ApiResponse<Void>> persistence(DataAccessException ex) {
        LoggerFactory.getLogger(OrderExceptionHandler.class)
                .error("Persistence error: {}", ex.getMessage(), ex);
        return ResponseEntity.status(503)
                .body(
                        ApiResponse.error(
                                503,
                                "Order persistence unavailable",
                                Map.of("errorCode", "PERSISTENCE_UNAVAILABLE")));
    }

    @Override
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleDataIntegrityViolation(
            DataIntegrityViolationException ex) {
        return persistence(ex);
    }

    @ExceptionHandler(OrderResourceAccess.OrderResourceMissing.class)
    ResponseEntity<ApiResponse<Void>> missing() {
        return ResponseEntity.status(404)
                .body(
                        ApiResponse.error(
                                404,
                                "Resource not found",
                                Map.of("errorCode", "RESOURCE_NOT_FOUND")));
    }
}
