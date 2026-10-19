package com.bf.recipe.uom.exception;

/**
 * Ngoại lệ ném ra khi cố gắng quy đổi giữa 2 đơn vị không thuộc cùng một nhóm đo lường
 * (ví dụ: đổi giữa Khối lượng 'kg' và Thể tích 'ml' hoặc Đếm rời 'quả').
 */
public class IncompatibleUnitException extends RuntimeException {

    public IncompatibleUnitException(String message) {
        super(message);
    }
}

