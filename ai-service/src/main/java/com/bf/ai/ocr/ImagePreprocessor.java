package com.bf.ai.ocr;

import com.bf.ai.config.OcrImageProperties;
import com.bf.ai.ocr.OcrModels.ProcessedImage;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.stereotype.Component;

@Component
public class ImagePreprocessor {
    public static final int MAX_POC_BYTES = 10 * 1024 * 1024; // 10 MiB
    private static final long MAX_IMAGE_PIXELS = 25_000_000;

    private final OcrImageProperties properties;

    public ImagePreprocessor(OcrImageProperties properties) {
        this.properties = properties;
    }

    public ProcessedImage preprocess(byte[] rawBytes) {
        if (rawBytes == null || rawBytes.length == 0) {
            throw new OcrException(400, "Bill image must not be empty");
        }
        if (rawBytes.length > MAX_POC_BYTES) {
            throw new OcrException(413, "Bill image exceeds maximum size of 10 MiB");
        }
        String contentType = detectContentType(rawBytes);
        String sha256 = sha256(rawBytes);

        BufferedImage decoded = decode(rawBytes);

        if (BillSkew.needsRetake(decoded)) {
            throw new OcrException(400, "Tilted bill image. Please retake the photo.");
        }
        int origW = decoded.getWidth();
        int origH = decoded.getHeight();
        int maxDim = properties.maxImageDimension();
        int longestSide = Math.max(origW, origH);

        if (longestSide <= maxDim) {
            return new ProcessedImage(
                    contentType,
                    sha256,
                    rawBytes.length,
                    rawBytes.length,
                    origW,
                    origH,
                    origW,
                    origH,
                    false,
                    rawBytes
            );
        }

        double scale = (double) maxDim / longestSide;
        int targetW = Math.max(1, (int) Math.round(origW * scale));
        int targetH = Math.max(1, (int) Math.round(origH * scale));

        BufferedImage resizedImage = new BufferedImage(targetW, targetH, BufferedImage.TYPE_INT_RGB);
        Graphics2D g = resizedImage.createGraphics();
        try {
            g.setColor(Color.WHITE);
            g.fillRect(0, 0, targetW, targetH);
            g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.drawImage(decoded, 0, 0, targetW, targetH, null);
        } finally {
            g.dispose();
        }

        byte[] encoded = encodeJpeg(resizedImage, properties.jpegQuality());
        return new ProcessedImage(
                "image/jpeg",
                sha256,
                rawBytes.length,
                encoded.length,
                origW,
                origH,
                targetW,
                targetH,
                true,
                encoded
        );
    }

    private static BufferedImage decode(byte[] rawBytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(rawBytes))) {
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new OcrException(400, "Unsupported or corrupted bill image");
            }
            ImageReader reader = readers.next();
            try {
                reader.setInput(input, true, true);
                if ((long) reader.getWidth(0) * reader.getHeight(0) > MAX_IMAGE_PIXELS) {
                    throw new OcrException(413, "Bill image exceeds maximum size of 25 megapixels");
                }
                return reader.read(0);
            } finally {
                reader.dispose();
            }
        } catch (IOException ex) {
            throw new OcrException(400, "Could not decode bill image", ex);
        }
    }

    public static String detectContentType(byte[] bytes) {
        if (bytes.length >= 8
                && bytes[0] == (byte) 0x89
                && bytes[1] == 'P'
                && bytes[2] == 'N'
                && bytes[3] == 'G'
                && bytes[4] == 0x0D
                && bytes[5] == 0x0A
                && bytes[6] == 0x1A
                && bytes[7] == 0x0A) {
            return "image/png";
        }
        if (bytes.length >= 3
                && bytes[0] == (byte) 0xFF
                && bytes[1] == (byte) 0xD8
                && bytes[2] == (byte) 0xFF) {
            return "image/jpeg";
        }
        throw new OcrException(400, "Only PNG and JPEG bill images are accepted");
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private byte[] encodeJpeg(BufferedImage image, float quality) {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpeg");
        if (!writers.hasNext()) {
            throw new OcrException(500, "No JPEG ImageWriter available");
        }
        ImageWriter writer = writers.next();
        try (
                var out = new ByteArrayOutputStream();
                ImageOutputStream ios = ImageIO.createImageOutputStream(out)
        ) {
            writer.setOutput(ios);
            ImageWriteParam param = writer.getDefaultWriteParam();
            if (param.canWriteCompressed()) {
                param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
                param.setCompressionQuality(quality);
            }
            writer.write(null, new IIOImage(image, null, null), param);
            ios.flush();
            return out.toByteArray();
        } catch (IOException e) {
            throw new OcrException(500, "Failed to encode resized JPEG", e);
        } finally {
            writer.dispose();
        }
    }
}
