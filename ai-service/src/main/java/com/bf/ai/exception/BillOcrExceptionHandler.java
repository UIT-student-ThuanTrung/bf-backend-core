package com.bf.ai.exception;

import com.bf.ai.ocr.OcrException;
import com.bf.common.dto.ApiResponse;
import java.util.Map;
import org.springframework.http.ResponseEntity;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;

@RestControllerAdvice
public class BillOcrExceptionHandler {

    @ExceptionHandler(OcrException.class)
    public ResponseEntity<ApiResponse<Void>> handleOcr(OcrException exception) {
        if (exception instanceof OcrRolloutException rollout) {
            return error(rollout.status(), rollout.code(), rollout.getMessage());
        }
        return switch (exception.status()) {
            case 400 -> error(400, "INVALID_IMAGE", exception.getMessage());
            case 403 -> error(403, "TENANT_REQUIRED", "A valid tenant is required");
            case 413 -> error(413, "IMAGE_TOO_LARGE", exception.getMessage());
            case 429 -> error(429, "OCR_RATE_LIMITED", "OCR provider rate limit exceeded");
            case 422, 502 -> error(502, "OCR_UPSTREAM_ERROR", "OCR provider returned an invalid response or failed");
            case 503 -> error(503, "OCR_UNAVAILABLE", "Dịch vụ OCR tạm thời không khả dụng. Vui lòng thử lại sau.");
            case 504 -> error(504, "OCR_TIMEOUT", exception.getMessage());
            default -> error(500, "OCR_INTERNAL_ERROR", "Could not process bill image");
        };
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleMaxSize() {
        return error(413, "IMAGE_TOO_LARGE", "Uploaded bill image exceeds 10 MiB limit");
    }

    @ExceptionHandler({MissingServletRequestPartException.class, MultipartException.class})
    public ResponseEntity<ApiResponse<Void>> handleInvalidMultipart() {
        return error(400, "INVALID_IMAGE", "A multipart bill image in the file part is required");
    }

    @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
    public ResponseEntity<ApiResponse<Void>> handleUnsupportedType() {
        return error(415, "UNSUPPORTED_MEDIA_TYPE", "Upload the bill image as multipart/form-data");
    }

    private static ResponseEntity<ApiResponse<Void>> error(int status, String code, String message) {
        return ResponseEntity.status(status).body(ApiResponse.error(status, message, Map.of("code", code)));
    }
}
