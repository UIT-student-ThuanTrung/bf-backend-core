package com.bf.recipe.exception;

/**
 * Ngoại lệ ném ra khi tài nguyên yêu cầu (món ăn, nguyên liệu, công thức) không tồn tại.
 */
public class ResourceNotFoundException extends RuntimeException {

    public ResourceNotFoundException(String message) {
        super(message);
    }
}

