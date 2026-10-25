package com.bf.recipe.uom.exception;

/**
 * Ngoại lệ ném ra khi tên đơn vị đo lường không hợp lệ hoặc không được hệ thống hỗ trợ.
 */
public class InvalidUnitException extends RuntimeException {

    public InvalidUnitException(String message) {
        super(message);
    }
}

