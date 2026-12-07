package com.bf.ai.api;

import com.bf.ai.controller.OcrPocController;
import com.bf.ai.ocr.OcrException;
import java.time.Instant;
import java.util.Map;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice(assignableTypes = OcrPocController.class)
@Order(0)
public class OcrExceptionHandler {

    @ExceptionHandler(OcrException.class)
    public ResponseEntity<Map<String, Object>> handleOcr(OcrException ex) {
        return ResponseEntity.status(ex.status()).body(Map.of(
                "timestamp", Instant.now().toString(),
                "status", ex.status(),
                "message", ex.getMessage()
        ));
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(MethodArgumentNotValidException ex) {
        String message = ex.getBindingResult().getFieldErrors().stream()
                .map(err -> err.getField() + ": " + err.getDefaultMessage())
                .findFirst()
                .orElse("Invalid request");
        return ResponseEntity.badRequest().body(Map.of(
                "timestamp", Instant.now().toString(),
                "status", 400,
                "message", message
        ));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<Map<String, Object>> handleMaxSize(MaxUploadSizeExceededException ex) {
        return ResponseEntity.status(413).body(Map.of(
                "timestamp", Instant.now().toString(),
                "status", 413,
                "message", "Uploaded bill image exceeds 10MB limit"
        ));
    }
}
