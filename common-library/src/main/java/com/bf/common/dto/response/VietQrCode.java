package com.bf.common.dto.response;

public record VietQrCode(String qrCode, String bankAccount, String callbackAccount, String reference) {
    public VietQrCode(String qrCode, String bankAccount, String callbackAccount) {
        this(qrCode, bankAccount, callbackAccount, null);
    }
}
