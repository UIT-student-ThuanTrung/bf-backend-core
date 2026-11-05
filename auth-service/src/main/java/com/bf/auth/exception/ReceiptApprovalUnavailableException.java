package com.bf.auth.exception;
public class ReceiptApprovalUnavailableException extends RuntimeException {
    public ReceiptApprovalUnavailableException(){super("Receipt approvals require a database role without RLS bypass");}
}
