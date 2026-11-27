package com.bf.auth.exception;

import com.bf.common.dto.ApiResponse;
import java.util.Map;
import com.bf.common.exception.BaseGlobalExceptionHandler;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.TransactionException;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Controller Advice toàn cục cho auth-service.
 * Kế thừa toàn bộ logic xử lý ngoại lệ chuẩn hóa từ BaseGlobalExceptionHandler của common-library.
 * Bổ sung xử lý lỗi phân quyền và xác thực của Spring Security.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends BaseGlobalExceptionHandler {

    @ExceptionHandler(TransactionException.class)
    public ResponseEntity<ApiResponse<Void>> unknownCommit(TransactionException failure) {
        return ResponseEntity.status(503).header("Cache-Control","no-store")
                .body(ApiResponse.error(503,"Transaction outcome unavailable"));
    }

    @ExceptionHandler(RevocationOperationException.class)
    public ResponseEntity<ApiResponse<Void>> revocation(RevocationOperationException ex) {
        return ResponseEntity.status(ex.status()).header("Cache-Control", "no-store")
                .body(ApiResponse.error(ex.status(), ex.getMessage()));
    }

    @ExceptionHandler(IdentityOperationException.class)
    public ResponseEntity<ApiResponse<Void>> identityOperation(IdentityOperationException ex) {
        var response = ResponseEntity.status(ex.status()).header("Cache-Control", "no-store");
        if (ex.status() == 429) response.header("Retry-After", Long.toString(Math.max(1, ex.retryAfterSeconds())));
        return response.body(ApiResponse.error(ex.status(),
                "Identity operation rejected", Map.of("reason", ex.reason())));
    }

    @ExceptionHandler(ReceiptApprovalUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> receiptApprovalUnavailable(ReceiptApprovalUnavailableException ex) {
        return ResponseEntity.status(503).body(ApiResponse.error(503,ex.getMessage()));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<ApiResponse<Void>> handleAccessDenied(AccessDeniedException ex) {
        ApiResponse<Void> response = ApiResponse.error(
                HttpStatus.FORBIDDEN.value(),
                "Access denied: You do not have permission to perform this action"
        );
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(response);
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<ApiResponse<Void>> handleAuthenticationException(AuthenticationException ex) {
        ApiResponse<Void> response = ApiResponse.error(
                HttpStatus.UNAUTHORIZED.value(),
                "Unauthorized: Authentication token is missing, invalid or expired"
        );
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED).body(response);
    }
}
