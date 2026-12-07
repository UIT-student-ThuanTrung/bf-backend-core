package com.bf.catalog.exception;

public final class RecipeOwnerFailure extends RuntimeException {

    private final int status;

    public RecipeOwnerFailure(int status, String code) {
        super(code);
        this.status = status;
    }

    public int status() {
        return status;
    }
}
