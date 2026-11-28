package com.bf.auth.exception;

public class RevocationOperationException extends RuntimeException {
    private final int status;
    public RevocationOperationException(int status) {
        super(status == 503 ? "Access authority unavailable" : "Access credential rejected");
        this.status = status;
    }
    public int status() { return status; }
}
