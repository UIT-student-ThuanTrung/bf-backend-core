package com.bf.recipe.exception;

/**
 * Ngoại lệ ném ra khi thông tin định lượng công thức không hợp lệ.
 */
public class InvalidRecipeException extends RuntimeException {

    public InvalidRecipeException(String message) {
        super(message);
    }
}

