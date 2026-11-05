package com.bf.inventory.api;

public class InventoryException extends RuntimeException {
    private final int status;
    public InventoryException(int status, String message) { super(message); this.status = status; }
    public int status() { return status; }
}
