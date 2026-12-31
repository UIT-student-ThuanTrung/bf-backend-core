package com.bf.cashflow;

import java.util.Map;
import java.time.Instant;
import com.bf.common.dto.ApiResponse;
import com.bf.cashflow.shift.CounterClient;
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
    @ExceptionHandler(CounterClient.PendingOrders.class)
    public ResponseEntity<ApiResponse<CounterClient.Blockers>> pending(CounterClient.PendingOrders ex) {
        return ResponseEntity.status(409).body(new ApiResponse<>(
                false, 409, ex.getReason(), ex.details(),
                Map.of("code", "SHIFT_ORDERS_PENDING"), Instant.now()));
    }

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
