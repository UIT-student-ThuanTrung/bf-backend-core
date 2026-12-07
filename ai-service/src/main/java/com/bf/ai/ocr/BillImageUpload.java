package com.bf.ai.ocr;

import java.io.IOException;
import org.springframework.web.multipart.MultipartFile;

public final class BillImageUpload {
    private BillImageUpload() {}

    public static byte[] read(MultipartFile file) {
        try {
            return file.getBytes();
        } catch (IOException failure) {
            throw new OcrException(400, "Failed to read uploaded bill image", failure);
        }
    }
}
