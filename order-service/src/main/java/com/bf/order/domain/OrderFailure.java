package com.bf.order.domain;

/** Business failures are mapped at the HTTP boundary; no SQL or dependency details escape. */
public class OrderFailure extends RuntimeException {
    private final int status;
    private final String code;
    public OrderFailure(int status, String code) {
        super(code);
        this.status = status;
        this.code = code;
    }
    public int status() { return status; }
    public String code() { return code; }
    public static OrderFailure conflict(String code) { return new OrderFailure(409, code); }
}
