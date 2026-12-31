package com.bf.catalog.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnResource;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Properties;

@Configuration
public class PhotoStorageConfig {
    public static final String LOCAL_BUCKET = "bf-menu";

    @Bean
    @Profile({"local", "default"})
    @ConditionalOnResource(resources = "file:${user.home}/.bf/local-photos/catalog.properties")
    public S3Client localPhotos() throws IOException {
        var credentials = new Properties();
        var path = Path.of(System.getProperty("user.home"), ".bf", "local-photos", "catalog.properties");
        try (var input = Files.newInputStream(path)) {
            credentials.load(input);
        }
        return client(URI.create("http://127.0.0.1:28333"), "us-east-1",
                credentials.getProperty("access"), credentials.getProperty("secret"));
    }

    @Bean
    @Profile("!local & !default")
    @ConditionalOnProperty(prefix = "bf.photos", name = {"endpoint", "access", "secret", "bucket"})
    public S3Client photoStorage(@Value("${bf.photos.endpoint}") URI endpoint,
                                 @Value("${bf.photos.region:us-east-1}") String region,
                                 @Value("${bf.photos.access}") String access,
                                 @Value("${bf.photos.secret}") String secret) {
        return client(endpoint, region, access, secret);
    }

    private static S3Client client(URI endpoint, String region, String access, String secret) {
        return S3Client.builder().endpointOverride(endpoint).region(Region.of(region)).forcePathStyle(true)
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(access, secret)))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .overrideConfiguration(c -> c.apiCallAttemptTimeout(Duration.ofSeconds(4))
                        .apiCallTimeout(Duration.ofSeconds(10))).build();
    }
}
