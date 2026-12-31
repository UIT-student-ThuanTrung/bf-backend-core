package com.bf.catalog.service;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import org.springframework.beans.factory.ObjectProvider;
import com.bf.catalog.config.PhotoStorageConfig;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;
import java.awt.Color;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;

@Service
public class ProductPhotoService {
    private final ObjectProvider<S3Client> clients;
    private final String bucket;

    @Autowired
    public ProductPhotoService(ObjectProvider<S3Client> clients, Environment environment) {
        this(clients, environment.matchesProfiles("local", "default")
                ? PhotoStorageConfig.LOCAL_BUCKET : environment.getProperty("bf.photos.bucket", ""));
    }

    public ProductPhotoService(ObjectProvider<S3Client> clients, String bucket) {
        this.clients = clients;
        this.bucket = bucket;
    }

    private S3Client storage() {
        S3Client client = clients.getIfAvailable();
        if (client == null || bucket.isBlank()) {
            throw unavailable();
        }
        return client;
    }

    private static ResponseStatusException unavailable() {
        return new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Kho ảnh tạm thời không khả dụng.");
    }

    private static String key(UUID tenant, UUID id) {
        return "tenants/" + tenant + "/products/" + id + ".jpg";
    }

    public UUID upload(UUID tenant, MultipartFile file) {
        byte[] jpeg = thumbnail(file);
        UUID id = UUID.randomUUID();
        try {
            storage().putObject(r -> r.bucket(bucket).key(key(tenant, id)).contentType("image/jpeg"),
                    RequestBody.fromBytes(jpeg));
            return id;
        } catch (SdkException error) {
            throw unavailable();
        }
    }

    public byte[] read(UUID tenant, UUID id) {
        try {
            return storage().getObjectAsBytes(r -> r.bucket(bucket).key(key(tenant, id))).asByteArray();
        } catch (S3Exception error) {
            if (error.statusCode() == 404) {
                throw new ResourceNotFoundException("Không tìm thấy ảnh món.");
            }
            throw unavailable();
        } catch (SdkException error) {
            throw unavailable();
        }
    }

    static byte[] thumbnail(MultipartFile file) {
        if (file.isEmpty() || file.getSize() > 5 * 1024 * 1024) {
            throw new BadRequestException("Chọn ảnh không rỗng, tối đa 5 MB.");
        }
        try (var input = file.getInputStream(); var stream = new MemoryCacheImageInputStream(input)) {
            var readers = ImageIO.getImageReaders(stream);
            if (!readers.hasNext()) {
                throw invalid();
            }
            var reader = readers.next();
            try {
                String format = reader.getFormatName();
                if (!("JPEG".equalsIgnoreCase(format) && "image/jpeg".equals(file.getContentType()))
                        && !("PNG".equalsIgnoreCase(format) && "image/png".equals(file.getContentType()))) {
                    throw invalid();
                }
                reader.setInput(stream, true, true);
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > 8192 || height > 8192 || (long) width * height > 20000000) {
                    throw new BadRequestException("Ảnh quá lớn. Chọn ảnh tối đa 20 megapixel và 8192 px mỗi chiều.");
                }
                var param = reader.getDefaultReadParam();
                int sample = Math.max(1, Math.max(width, height) / 640);
                param.setSourceSubsampling(sample, sample, 0, 0);
                return resize(reader.read(0, param));
            } finally {
                reader.dispose();
            }
        } catch (IOException | IllegalArgumentException | IndexOutOfBoundsException error) {
            throw invalid();
        }
    }

    private static BadRequestException invalid() {
        return new BadRequestException("Tệp không phải ảnh JPEG hoặc PNG hợp lệ.");
    }

    private static byte[] resize(BufferedImage source) throws IOException {
        double ratio = Math.min(1, 640.0 / Math.max(source.getWidth(), source.getHeight()));
        int w = Math.max(1, (int) Math.round(source.getWidth() * ratio));
        int h = Math.max(1, (int) Math.round(source.getHeight() * ratio));
        var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
            graphics.drawImage(source, 0, 0, w, h, Color.WHITE, null);
        } finally {
            graphics.dispose();
        }
        var out = new ByteArrayOutputStream();
        ImageIO.write(image, "jpeg", out);
        return out.toByteArray();
    }
}
