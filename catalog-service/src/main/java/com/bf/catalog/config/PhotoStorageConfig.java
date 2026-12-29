package com.bf.catalog.config;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.http.apache.ApacheHttpClient;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import javax.net.ssl.TrustManagerFactory;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.time.Duration;

@Configuration
@ConditionalOnProperty(prefix = "bf.photos", name = {"endpoint", "access", "secret", "bucket"})
public class PhotoStorageConfig {
    @Bean
    public S3Client photoStorage(@Value("${bf.photos.endpoint}") URI endpoint,
                                 @Value("${bf.photos.region:us-east-1}") String region,
                                 @Value("${bf.photos.access}") String access,
                                 @Value("${bf.photos.secret}") String secret,
                                 Environment environment) throws GeneralSecurityException, IOException {
        var builder = S3Client.builder().endpointOverride(endpoint).region(Region.of(region)).forcePathStyle(true);
        if (environment.matchesProfiles("local") && endpoint.getHost() != null
                && endpoint.getHost().endsWith(".r2.cloudflarestorage.com")) {
            if (!"https".equalsIgnoreCase(endpoint.getScheme())) {
                throw new IllegalArgumentException("Cloudflare R2 requires HTTPS");
            }
            // IntelliJ uses a private trust store for service-to-service TLS. Only R2 needs public roots.
            var roots = Path.of(System.getProperty("java.home"), "lib", "security", "cacerts");
            var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(KeyStore.getInstance(roots.toFile(), (char[]) null));
            builder.httpClientBuilder(ApacheHttpClient.builder().tlsTrustManagersProvider(trust::getTrustManagers));
        }
        return builder
                .credentialsProvider(StaticCredentialsProvider.create(AwsBasicCredentials.create(access, secret)))
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .overrideConfiguration(c -> c.apiCallAttemptTimeout(Duration.ofSeconds(4))
                        .apiCallTimeout(Duration.ofSeconds(10))).build();
    }
}
