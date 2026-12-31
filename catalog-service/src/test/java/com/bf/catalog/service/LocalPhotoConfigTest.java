package com.bf.catalog.service;

import com.bf.catalog.config.PhotoStorageConfig;
import org.junit.jupiter.api.Test;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.core.env.MapPropertySource;
import org.springframework.web.server.ResponseStatusException;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LocalPhotoConfigTest {
    @Test
    void localAndDefaultIgnoreRemoteEvenIfConfigured() {
        for (String profile : new String[]{"local", "default"}) {
            try (var ctx = new AnnotationConfigApplicationContext()) {
                ctx.getEnvironment().setActiveProfiles(profile);
                ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource("legacy", Map.of(
                        "bf.photos.endpoint", "https://unreachable.invalid",
                        "bf.photos.bucket", "foreign", "bf.photos.access", "unused",
                        "bf.photos.secret", "unused")));
                ctx.register(PhotoStorageConfig.class, ProductPhotoService.class);
                ctx.refresh();
                assertThat(ctx.containsBean("photoStorage")).isFalse();
                var client = ctx.getBeanProvider(S3Client.class).getIfAvailable();
                if (client == null) {
                    assertThatThrownBy(() -> ctx.getBean(ProductPhotoService.class)
                            .read(UUID.randomUUID(), UUID.randomUUID()))
                            .isInstanceOf(ResponseStatusException.class);
                } else {
                    assertThat(client.serviceClientConfiguration().endpointOverride())
                            .contains(URI.create("http://127.0.0.1:28333"));
                }
            }
        }
    }
}
