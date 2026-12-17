package com.bf.cashflow;

import com.bf.common.dto.ApiResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.server.ResponseStatusException;
import com.bf.common.exception.BaseGlobalExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Controller Advice toàn cục cho cashflow-service.
 * Kế thừa toàn bộ logic xử lý ngoại lệ chuẩn hóa từ BaseGlobalExceptionHandler của common-library.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler extends BaseGlobalExceptionHandler {
    @Override
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<ApiResponse<Void>> handleResponseStatus(ResponseStatusException ex) {
        int status = ex.getStatusCode().value();
        if (status == 404 || status == 403) {
            log.warn("Cashflow resource not visible in current scope, status={}", status);
        }
        return super.handleResponseStatus(ex);
    }
}
