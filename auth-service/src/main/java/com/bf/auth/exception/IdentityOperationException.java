package com.bf.auth.exception;

/** Only public reason codes belong in this exception; never include submitted credentials. */
public final class IdentityOperationException extends RuntimeException {
    private final int status;
    private final String reason;
    private final long retryAfterSeconds;

    public IdentityOperationException(int status, String reason) {
        this(status, reason, 0);
    }

    public IdentityOperationException(int status, String reason, long retryAfterSeconds) {
        super("Identity operation rejected");
        this.status = status;
        this.reason = reason;
        this.retryAfterSeconds = retryAfterSeconds;
    }

    public int status() { return status; }
    public String reason() { return reason; }
    public long retryAfterSeconds() { return retryAfterSeconds; }
}
