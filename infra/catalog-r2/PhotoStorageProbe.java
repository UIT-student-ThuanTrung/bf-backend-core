import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Arrays;
import java.util.UUID;
import software.amazon.awssdk.auth.credentials.AwsBasicCredentials;
import software.amazon.awssdk.auth.credentials.StaticCredentialsProvider;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.S3Exception;

class PhotoStorageProbe {
    public static void main(String[] args) {
        String key = "checks/catalog-" + UUID.randomUUID();
        String operation = "configure";
        try {
            var input = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
            var endpoint = URI.create(input.readLine());
            String bucket = input.readLine();
            var credentials = AwsBasicCredentials.create(input.readLine(), input.readLine());
            try (var client = S3Client.builder().endpointOverride(endpoint).region(Region.of("auto"))
                    .forcePathStyle(true).credentialsProvider(StaticCredentialsProvider.create(credentials))
                    .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                    .overrideConfiguration(c -> c.apiCallAttemptTimeout(Duration.ofSeconds(4))
                            .apiCallTimeout(Duration.ofSeconds(10))).build()) {
                byte[] payload = key.getBytes(StandardCharsets.UTF_8);
                operation = "PUT";
                client.putObject(r -> r.bucket(bucket).key(key), RequestBody.fromBytes(payload));
                operation = "GET";
                try {
                    byte[] received = client.getObjectAsBytes(r -> r.bucket(bucket).key(key)).asByteArray();
                    if (!Arrays.equals(payload, received)) throw new IllegalStateException();
                } finally {
                    client.deleteObject(r -> r.bucket(bucket).key(key));
                }
                System.out.println("PASS S3 PUT / GET / DELETE");
            }
        } catch (Exception failure) {
            String detail = failure instanceof S3Exception s3 ? "HTTP " + s3.statusCode()
                    : failure.getClass().getSimpleName();
            System.err.println("S3 check failed at " + operation + " or cleanup: " + detail + " (" + key + ")");
            System.exit(1);
        }
    }
}
