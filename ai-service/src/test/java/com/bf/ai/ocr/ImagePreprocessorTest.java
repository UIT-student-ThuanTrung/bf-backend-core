package com.bf.ai.ocr;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.ai.config.OcrImageProperties;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ImagePreprocessorTest {

    private final ImagePreprocessor preprocessor = new ImagePreprocessor(
            new OcrImageProperties(1600, 0.85f)
    );

    @Test
    void preservesSmallPngWithoutResizing() throws IOException {
        byte[] png = createTestImage(800, 600, "png");

        var result = preprocessor.preprocess(png);

        assertThat(result.contentType()).isEqualTo("image/png");
        assertThat(result.resized()).isFalse();
        assertThat(result.originalWidth()).isEqualTo(800);
        assertThat(result.originalHeight()).isEqualTo(600);
        assertThat(result.processedWidth()).isEqualTo(800);
        assertThat(result.processedHeight()).isEqualTo(600);
        assertThat(result.sha256()).hasSize(64);
        assertThat(result.processedContent()).isEqualTo(png);
    }

    @Test
    void resizesOversizedImageToMaxDimensionAsJpeg() throws IOException {
        byte[] largePng = createTestImage(2400, 1200, "png");

        var result = preprocessor.preprocess(largePng);

        assertThat(result.resized()).isTrue();
        assertThat(result.contentType()).isEqualTo("image/jpeg");
        assertThat(result.originalWidth()).isEqualTo(2400);
        assertThat(result.originalHeight()).isEqualTo(1200);
        assertThat(result.processedWidth()).isEqualTo(1600);
        assertThat(result.processedHeight()).isEqualTo(800);
        assertThat(ImagePreprocessor.detectContentType(result.processedContent())).isEqualTo("image/jpeg");
    }

    @Test
    void rejectsUnsupportedFileBytes() {
        assertThatThrownBy(() -> preprocessor.preprocess("not an image".getBytes()))
                .isInstanceOf(OcrException.class)
                .hasMessageContaining("Only PNG and JPEG");
    }

    @Test
    void rejectsTiltedRowsInEitherDirectionButAllowsSlightSkew() throws IOException {
        for (int degrees : new int[]{-15, 2, 9}) {
            var image = new BufferedImage(640, 480, BufferedImage.TYPE_INT_RGB);
            var graphics = image.createGraphics();
            graphics.setColor(Color.WHITE);
            graphics.fillRect(0, 0, 640, 480);
            graphics.rotate(Math.toRadians(degrees), 320, 240);
            graphics.setColor(Color.BLACK);
            graphics.fillRect(60, 150, 520, 3);
            graphics.fillRect(60, 300, 520, 3);
            graphics.dispose();
            var out = new ByteArrayOutputStream();
            ImageIO.write(image, "png", out);
            if (degrees == 2) {
                assertThat(preprocessor.preprocess(out.toByteArray()).resized()).isFalse();
            } else {
                assertThatThrownBy(() -> preprocessor.preprocess(out.toByteArray()))
                        .isInstanceOf(OcrException.class)
                        .hasMessageContaining("retake");
            }
        }
    }

    private static byte[] createTestImage(int width, int height, String format) throws IOException {
        var img = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        var g = img.createGraphics();
        g.setColor(Color.WHITE);
        g.fillRect(0, 0, width, height);
        g.setColor(Color.BLACK);
        g.drawRect(10, 10, width - 20, height - 20);
        g.dispose();

        var out = new ByteArrayOutputStream();
        ImageIO.write(img, format, out);
        return out.toByteArray();
    }
}
