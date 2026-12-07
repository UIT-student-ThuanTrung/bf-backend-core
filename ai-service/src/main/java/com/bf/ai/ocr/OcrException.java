package com.bf.ai.ocr;

public class OcrException extends RuntimeException {
    private final int status;

    public OcrException(int status, String message) {
        super(message);
        this.status = status;
    }

    public OcrException(int status, String message, Throwable cause) {
        super(message, cause);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
