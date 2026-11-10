package com.bf.recipe.exception;

import com.bf.common.dto.ApiResponse;
import com.bf.common.exception.BaseGlobalExceptionHandler;
import com.bf.recipe.uom.exception.IncompatibleUnitException;
import com.bf.recipe.uom.exception.InvalidUnitException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Xử lý tập trung các ngoại lệ đặc thù trong recipe-service,
 * kế thừa toàn bộ logic xử lý chuẩn tắc từ BaseGlobalExceptionHandler của common-library.
 */
@RestControllerAdvice
@Slf4j
public class GlobalExceptionHandler extends BaseGlobalExceptionHandler {

    @ExceptionHandler(jakarta.validation.ConstraintViolationException.class)
    public ResponseEntity<ApiResponse<Void>> handleConstraintViolation(jakarta.validation.ConstraintViolationException ex) {
        return ResponseEntity.badRequest().body(ApiResponse.error(400, "Tham số không hợp lệ"));
    }

    @ExceptionHandler(InvalidRecipeException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidRecipe(InvalidRecipeException ex) {
        ApiResponse<Void> response = ApiResponse.error(
                HttpStatus.BAD_REQUEST.value(),
                ex.getMessage()
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    @ExceptionHandler(DuplicateRecipeItemException.class)
    public ResponseEntity<ApiResponse<Void>> handleDuplicateRecipeItem(DuplicateRecipeItemException ex) {
        ApiResponse<Void> response = ApiResponse.error(
                HttpStatus.CONFLICT.value(),
                ex.getMessage()
        );
        return ResponseEntity.status(HttpStatus.CONFLICT).body(response);
    }

    @ExceptionHandler(IncompatibleUnitException.class)
    public ResponseEntity<ApiResponse<Void>> handleIncompatibleUnit(IncompatibleUnitException ex) {
        ApiResponse<Void> response = ApiResponse.error(
                HttpStatus.UNPROCESSABLE_ENTITY.value(),
                ex.getMessage()
        );
        return ResponseEntity.status(HttpStatus.UNPROCESSABLE_ENTITY).body(response);
    }

    @ExceptionHandler(InvalidUnitException.class)
    public ResponseEntity<ApiResponse<Void>> handleInvalidUnit(InvalidUnitException ex) {
        ApiResponse<Void> response = ApiResponse.error(
                HttpStatus.BAD_REQUEST.value(),
                ex.getMessage()
        );
        return ResponseEntity.status(HttpStatus.BAD_REQUEST).body(response);
    }

    @ExceptionHandler(ServiceUnavailableException.class)
    public ResponseEntity<ApiResponse<Void>> handleServiceUnavailable(ServiceUnavailableException ex) {
        ApiResponse<Void> response = ApiResponse.error(
                HttpStatus.SERVICE_UNAVAILABLE.value(),
                ex.getMessage()
        );
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(response);
    }
}
