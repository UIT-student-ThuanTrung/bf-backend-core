package com.bf.inventory.api;

public class InventoryException extends RuntimeException {
    private final int status;
    private final String errorCode;
    public InventoryException(int status, String message) { this(status,null,message); }
    public InventoryException(int status,String errorCode,String message) {
        super(message);this.status=status;this.errorCode=errorCode;
    }
    public int status() { return status; }
    public String errorCode() { return errorCode; }
}
