package com.bf.ai.exception;

import com.bf.ai.ocr.OcrException;

public class OcrRolloutException extends OcrException {

    private final String code;

    public OcrRolloutException(int status, String code, String message) {
        super(status, message);
        this.code = code;
    }

    public String code() {
        return code;
    }
}
