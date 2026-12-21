package com.bf.catalog.service;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.core.ResponseBytes;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.GetObjectRequest;
import software.amazon.awssdk.services.s3.model.GetObjectResponse;
import software.amazon.awssdk.services.s3.model.S3Exception;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.UUID;
import java.util.function.Consumer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import org.mockito.ArgumentMatchers;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ProductPhotoServiceTest {
    private static MockMultipartFile png() throws IOException {
        var out = new ByteArrayOutputStream();
        ImageIO.write(new BufferedImage(1280, 640, BufferedImage.TYPE_INT_ARGB), "png", out);
        return new MockMultipartFile("file", "food.png", "image/png", out.toByteArray());
    }

    @Test
    void resizesAndReencodes() throws IOException {
        byte[] bytes = ProductPhotoService.thumbnail(png());
        assertThat(bytes).startsWith((byte) 0xff, (byte) 0xd8);
        var image = ImageIO.read(new ByteArrayInputStream(bytes));
        assertThat(image.getWidth()).isEqualTo(640);
        assertThat(image.getHeight()).isEqualTo(320);
    }

    @Test
    void rejectsOversizeInvalidAndMismatchedFiles() throws IOException {
        for (byte[] bytes : new byte[][] {new byte[0], new byte[5300000], {1, 2, 3}, png().getBytes()}) {
            var file = new MockMultipartFile("file", "food.jpg", "image/jpeg", bytes);
            assertThatThrownBy(() -> ProductPhotoService.thumbnail(file)).isInstanceOf(BadRequestException.class);
        }
    }

    @Test
    void scopesObjectToTenantEvenForSameId() {
        var client = mock(S3Client.class);
        var beans = new StaticListableBeanFactory();
        beans.addBean("s3", client);
        var service = new ProductPhotoService(beans.getBeanProvider(S3Client.class), "menu");
        UUID tenant = UUID.randomUUID();
        UUID id = UUID.randomUUID();
        when(client.getObjectAsBytes(ArgumentMatchers.<Consumer<GetObjectRequest.Builder>>any()))
                .thenAnswer(call -> {
                    var builder = GetObjectRequest.builder();
                    Consumer<GetObjectRequest.Builder> request = call.getArgument(0);
                    request.accept(builder);
                    assertThat(builder.build().bucket()).isEqualTo("menu");
                    if (!builder.build().key().equals("tenants/" + tenant + "/products/" + id + ".jpg")) {
                        throw S3Exception.builder().statusCode(404).build();
                    }
                    return ResponseBytes.fromByteArray(GetObjectResponse.builder().build(), new byte[] {42});
                });
        assertThat(service.read(tenant, id)).containsExactly(42);
        assertThatThrownBy(() -> service.read(UUID.randomUUID(), id)).isInstanceOf(ResourceNotFoundException.class);
    }

    @Test
    void missingStorageDoesNotPretendUploadSucceeded() {
        var beans = new StaticListableBeanFactory();
        var service = new ProductPhotoService(beans.getBeanProvider(S3Client.class), "");
        assertThatThrownBy(() -> service.upload(UUID.randomUUID(), png())).isInstanceOf(ResponseStatusException.class);
    }
}
