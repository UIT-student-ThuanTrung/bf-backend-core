package com.bf.catalog.evidence;

import com.bf.common.dto.ApiResponse;
import org.springframework.core.annotation.Order;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.Map;

@RestControllerAdvice(assignableTypes = EvidenceController.class)
@Order(-100)
class EvidenceControllerAdvice {

    @ExceptionHandler(EvidenceFailure.class)
    ResponseEntity<ApiResponse<Void>> failure(EvidenceFailure failure) {
        return ResponseEntity.status(failure.status)
                .body(ApiResponse.error(failure.status, "Catalog evidence request rejected",
                        Map.of("errorCode", failure.code)));
    }
}
