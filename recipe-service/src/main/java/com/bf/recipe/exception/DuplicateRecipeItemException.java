package com.bf.recipe.exception;

/**
 * Ngoại lệ ném ra khi danh sách nguyên liệu của một công thức chứa nguyên liệu bị trùng lặp.
 */
public class DuplicateRecipeItemException extends RuntimeException {

    public DuplicateRecipeItemException(String message) {
        super(message);
    }
}

