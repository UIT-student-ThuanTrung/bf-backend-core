package com.bf.catalog.exception;

public final class QuoteFailure extends RuntimeException {

    private final int status;

    public QuoteFailure(int status, String code) {
        super(code);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
