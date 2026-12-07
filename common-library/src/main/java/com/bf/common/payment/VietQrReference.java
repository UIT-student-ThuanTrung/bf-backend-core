package com.bf.common.payment;

import java.security.SecureRandom;

public final class VietQrReference {
    private static final SecureRandom RANDOM = new SecureRandom();

    private static final String ALPHABET = "ABCDEFGHJKLMNPQRSTUVWXYZ23456789";

    private VietQrReference() {}

    public static String newPayment() {
        return "P" + suffix();
    }

    public static String newVerification() {
        return "V" + suffix();
    }

    private static String suffix() {
        var value = new StringBuilder(12);
        for (int i = 0; i < 12; i++) {
            value.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
        }
        return value.toString();
    }
}
