package com.bf.ai.ocr;

import java.awt.image.BufferedImage;

final class BillSkew {
    private BillSkew() {
    }

    // Project dark upper edges onto candidate row angles. Require two long, separate
    // parallel rules so a logo or isolated pen stroke cannot decide image quality.
    static boolean needsRetake(BufferedImage image) {
        int width = image.getWidth();
        int height = image.getHeight();
        if (width < 100 || height < 100) {
            return false;
        }
        int step = Math.max(1, (Math.max(width, height) + 511) / 512);
        int columns = width / step;
        if (columns < 80) {
            return false;
        }
        int[][] votes = new int[61][height / step + 2 * columns + 3];
        for (int x = 0; x < columns; x++) {
            int[] offsets = new int[votes.length];
            for (int i = 0; i < offsets.length; i++) {
                offsets[i] = columns - (int) Math.round(x * Math.tan(Math.toRadians(i - 30)));
            }
            boolean dark = false;
            for (int y = 0; y < height; y += step) {
                int rgb = image.getRGB(x * step, y);
                boolean ink = (rgb >>> 24) > 128 && ((rgb >>> 8) & 255) < 155;
                if (ink && !dark) {
                    for (int i = 0; i < votes.length; i++) {
                        votes[i][y / step + offsets[i]]++;
                    }
                }
                dark = ink;
            }
        }
        int bestScore = 0;
        int angle = 0;
        for (int i = 0; i < votes.length; i++) {
            int first = -1;
            int score = 0;
            int[] row = votes[i];
            for (int j = 1; j < row.length - 1; j++) {
                int count = row[j - 1] + row[j] + row[j + 1];
                if (count >= columns * 0.45 && count <= columns * 1.1) {
                    if (first < 0) {
                        first = j;
                    }
                    score = Math.max(score, count);
                    if (j - first > 8 && score > bestScore) {
                        bestScore = score;
                        angle = i - 30;
                    }
                }
            }
        }
        return Math.abs(angle) >= 6;
    }
}
