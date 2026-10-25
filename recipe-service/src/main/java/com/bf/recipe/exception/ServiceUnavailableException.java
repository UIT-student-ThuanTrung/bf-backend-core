package com.bf.recipe.exception;

/**
 * Ngoại lệ ném ra khi dịch vụ phụ thuộc liên mạng (Catalog hoặc Inventory) bị gián đoạn, lỗi 5xx hoặc timeout.
 */
public class ServiceUnavailableException extends RuntimeException {

    public ServiceUnavailableException(String message) {
        super(message);
    }

    public ServiceUnavailableException(String message, Throwable cause) {
        super(message, cause);
    }
}

