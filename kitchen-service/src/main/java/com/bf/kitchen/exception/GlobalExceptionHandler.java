package com.bf.kitchen.exception;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BaseGlobalExceptionHandler;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Controller Advice toàn cục cho kitchen-service.
 * Kế thừa toàn bộ logic xử lý ngoại lệ chuẩn hóa từ BaseGlobalExceptionHandler của common-library.
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler extends BaseGlobalExceptionHandler {

    @ExceptionHandler(HttpMessageNotReadableException.class)
    @Override
    public ResponseEntity<ApiResponse<Void>> handleHttpMessageNotReadable(HttpMessageNotReadableException ex) {
        log.warn("[KITCHEN] HttpMessageNotReadableException: {}", ex.getMessage(), ex);
        String causeMsg = (ex.getMostSpecificCause() != null) ? ex.getMostSpecificCause().getMessage() : ex.getMessage();
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(ApiResponse.error(HttpStatus.BAD_REQUEST.value(), causeMsg != null ? causeMsg : "Malformed JSON request body"));
    }
}

