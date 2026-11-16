package com.bf.kitchen.exception;

import com.bf.common.exception.BaseGlobalExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Controller Advice toàn cục cho kitchen-service.
 * Kế thừa toàn bộ logic xử lý ngoại lệ chuẩn hóa từ BaseGlobalExceptionHandler của common-library.
 */
@RestControllerAdvice
public class GlobalExceptionHandler extends BaseGlobalExceptionHandler {
}
