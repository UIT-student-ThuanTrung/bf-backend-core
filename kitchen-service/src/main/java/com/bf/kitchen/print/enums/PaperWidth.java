package com.bf.kitchen.print.enums;

public enum PaperWidth {
    MM_58(32, 58),
    MM_80(48, 80),
    LABEL_40X30(24, 40),
    LABEL_50X30(30, 50);

    private final int lineChars;
    private final int widthMm;

    PaperWidth(int lineChars, int widthMm) {
        this.lineChars = lineChars;
        this.widthMm = widthMm;
    }

    public int getLineChars() {
        return lineChars;
    }

    public int getWidthMm() {
        return widthMm;
    }
}
