package com.bf.auth;

import com.bf.auth.client.VietQrClient;
import com.bf.auth.config.VietQrCallbackPasswords;
import com.bf.auth.service.AuthSqlScope;
import com.bf.auth.service.VietQrMerchantService;
import com.bf.common.dto.request.VietQrGenerationRequest;
import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrCode;
import com.bf.common.security.VietQrCredentials;
import java.nio.charset.StandardCharsets;
import org.springframework.web.server.ResponseStatusException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import com.bf.auth.config.JwtProperties;
import com.bf.auth.config.RsaKeyProvider;
import com.bf.auth.entity.Branch;
import com.bf.auth.repository.BranchRepository;
import com.bf.auth.service.AccessVerificationService;
import com.bf.auth.service.AccessVerificationService.Decision;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import javax.sql.DataSource;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
    "server.address=127.0.0.1",
    "spring.datasource.url=jdbc:h2:mem:paymentsettings;DB_CLOSE_DELAY=-1;MODE=PostgreSQL",
    "VIETQR_AUTH_INTERNAL_SECRET=fixture-internal-vietqr"
})
@ActiveProfiles("test")
class PaymentSettingsHttpIntegrationTest {

    private static final String ACCOUNT = "00123456";

    private static final String TEST_SECRET = "fixture-value-for-webhook";

    @LocalServerPort
    private int port;

    @Autowired
    private BranchRepository branches;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private JwtProperties jwtProperties;

    @Autowired
    private RsaKeyProvider keys;

    @MockitoBean
    private AccessVerificationService verification;

    @MockitoBean
    private VietQrClient provider;

    @MockitoBean
    private VietQrCallbackPasswords callbackPasswords;

    @MockitoSpyBean
    private AuthSqlScope sqlScope;

    @Autowired
    private VietQrMerchantService vietQr;

    private final HttpClient client = HttpClient.newHttpClient();

    @DynamicPropertySource
    static void setWebhookEncryptionKey(DynamicPropertyRegistry registry) {
        byte[] key = new byte[32];
        new SecureRandom().nextBytes(key);
        registry.add("auth.payment-settings.webhook-key", () -> Base64.getEncoder().encodeToString(key));
    }

    @BeforeAll
    static void installMigration(@Autowired JdbcTemplate jdbc, @Autowired DataSource dataSource) {
        jdbc.execute("DROP TABLE branch_payment_settings");
        new ResourceDatabasePopulator(
                new ClassPathResource("db/migration/V18__branch_payment_settings.sql"),
                new ClassPathResource("db/migration/V19__vietqr_verification.sql"),
                new ClassPathResource("db/migration/V31__vietqr_verification_amount.sql"))
                .execute(dataSource);
    }

    @Test
    void storesSettingsPerBranchAndAuditsOwnerChangesWithoutSecrets() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID ownerId = UUID.randomUUID();
        UUID branchId = createBranch(tenantId);
        UUID siblingBranchId = createBranch(tenantId);
        String token = token(ownerId, tenantId, "OWNER");

        HttpResponse<String> initial = call(branchId, token, null);
        assertThat(initial.statusCode()).isEqualTo(200);
        assertThat(initial.body()).contains("\"cashEnabled\":true", "\"webhookSecretConfigured\":false");

        HttpResponse<String> updated = call(branchId, token, settings(ACCOUNT, false, TEST_SECRET));
        assertThat(updated.statusCode()).isEqualTo(200);
        assertThat(updated.headers().firstValue("Cache-Control")).hasValue("no-store");
        assertThat(updated.body()).contains(ACCOUNT, "\"webhookSecretConfigured\":true").doesNotContain(TEST_SECRET);
        assertThat(ciphertext(tenantId, branchId)).startsWith("v1.").doesNotContain(TEST_SECRET);
        String storedSecret = ciphertext(tenantId, branchId);

        assertThat(call(branchId, token, settings(ACCOUNT, false, null)).statusCode()).isEqualTo(200);
        assertThat(ciphertext(tenantId, branchId)).isEqualTo(storedSecret);
        var audits = jdbc.queryForList("""
                SELECT changed_fields FROM branch_payment_settings_audit
                WHERE tenant_id = ? AND branch_id = ? AND actor_id = ?
                """, String.class, tenantId, branchId, ownerId);
        assertThat(audits).singleElement().asString()
                .contains("accountNumber", "vatRate", "webhookSecret").doesNotContain(ACCOUNT, TEST_SECRET);

        HttpResponse<String> sibling = call(siblingBranchId, token, null);
        assertThat(sibling.statusCode()).isEqualTo(200);
        assertThat(sibling.body()).doesNotContain(ACCOUNT);

        HttpResponse<String> changedAccount = call(branchId, token, settings("00654321", false, null));
        assertThat(changedAccount.statusCode()).isEqualTo(200);
        assertThat(changedAccount.body()).contains("\"webhookSecretConfigured\":false");
        assertThat(ciphertext(tenantId, branchId)).isNull();
    }

    @Test
    void rejectsStaffAndCrossTenantAccess() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID branchId = createBranch(tenantId);
        String cashier = token(UUID.randomUUID(), tenantId, "CASHIER");
        String otherOwner = token(UUID.randomUUID(), UUID.randomUUID(), "OWNER");

        assertThat(call(branchId, cashier, null).statusCode()).isEqualTo(403);
        assertThat(call(branchId, cashier, settings(ACCOUNT, false, null)).statusCode()).isEqualTo(403);
        assertThat(call(branchId, otherOwner, null).statusCode()).isEqualTo(404);
        assertThat(call(branchId, otherOwner, settings(ACCOUNT, false, null)).statusCode()).isEqualTo(404);
    }

    @Test
    void rejectsEnablingVietQrBeforeVerificationAndInvalidVat() throws Exception {
        UUID tenantId = UUID.randomUUID();
        UUID branchId = createBranch(tenantId);
        String token = token(UUID.randomUUID(), tenantId, "OWNER");

        HttpResponse<String> unverified = call(branchId, token, settings(ACCOUNT, true, TEST_SECRET));
        assertThat(unverified.statusCode()).isEqualTo(400);
        assertThat(unverified.body()).contains("Verify VietQR").doesNotContain(TEST_SECRET);

        String invalidVat = settings(ACCOUNT, false, null).replace("8.00", "100.01");
        assertThat(call(branchId, token, invalidVat).statusCode()).isEqualTo(400);
        assertThat(call(branchId, token, null).body()).doesNotContain(ACCOUNT);
    }

    private UUID createBranch(UUID tenantId) {
        String branchCode = UUID.randomUUID().toString().substring(0, 12);
        return branches.save(Branch.builder().tenantId(tenantId).branchCode(branchCode).name("Test branch")
                .build()).getId();
    }

    @Test
    void verifiesReceivingAccountAndInvalidatesBearerWhenCredentialChanges() throws Exception {
        UUID tenant = UUID.randomUUID();
        UUID branch = createBranch(tenant);
        UUID owner = UUID.randomUUID();
        String jwt = token(owner, tenant, "OWNER");
        assertThat(call(branch, jwt, settings(ACCOUNT, false, null)).statusCode()).isEqualTo(200);
        assertThat(ciphertext(tenant, branch)).isNull();
        when(provider.generate(anyString(), eq(ACCOUNT), anyString(), any(VietQrGenerationRequest.class)))
                .thenReturn(new VietQrCode("simulated-qr", ACCOUNT, null));
        String callbackPassword = "deploy-only-credential-fixture";
        when(callbackPasswords.require(tenant, branch)).thenReturn(callbackPassword);

        var firstSession = vietQr.startVerification(tenant, branch, owner);
        assertThat(firstSession.amount()).isEqualTo(2_000);
        String generatedSecret = ciphertext(tenant, branch);
        assertThat(generatedSecret).startsWith("v1.");
        jdbc.update("""
                UPDATE branch_payment_settings SET viet_qr_verification_amount = NULL
                WHERE tenant_id = ? AND branch_id = ?
                """, tenant, branch);
        vietQr.confirmVerification(tenant, branch, new VietQrTransfer(
                firstSession.reference(), ACCOUNT, 1_000L, "C", "legacy-1", "legacy-bank-1",
                Instant.now().toEpochMilli()));

        var session = vietQr.startVerification(tenant, branch, owner);
        assertThat(ciphertext(tenant, branch)).isEqualTo(generatedSecret);
        String basic = "Basic " + Base64.getEncoder().encodeToString(
                (branch + ":" + callbackPassword).getBytes(StandardCharsets.UTF_8));
        String bearer = "Bearer " + vietQr.issueToken(tenant, branch, basic).accessToken();
        String path = "http://127.0.0.1:" + port + "/internal/v1/vietqr/" + tenant + "/" + branch + "/validate";
        var unauthenticated = HttpRequest.newBuilder(URI.create(path)).header("Authorization", bearer)
                .POST(HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(5)).build();
        assertThat(client.send(unauthenticated, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(401);
        var authenticated = HttpRequest.newBuilder(URI.create(path)).header("Authorization", bearer)
                .header(VietQrCredentials.AUTH_INTERNAL, "fixture-internal-vietqr")
                .POST(HttpRequest.BodyPublishers.noBody()).timeout(Duration.ofSeconds(5)).build();
        assertThat(client.send(authenticated, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
        assertThatThrownBy(() -> vietQr.verifyToken(tenant, createBranch(tenant), bearer))
                .isInstanceOf(ResponseStatusException.class);
        long now = Instant.now().toEpochMilli();
        assertThatThrownBy(() -> vietQr.confirmVerification(tenant, branch,
                new VietQrTransfer(session.reference(), ACCOUNT, 1_000L, "C", "VT1", "B1", now)))
                .isInstanceOf(ResponseStatusException.class);
        var transfer = new VietQrTransfer(session.reference(), ACCOUNT, session.amount(), "C", "VT1", "B1", now);
        org.mockito.Mockito.clearInvocations(sqlScope);
        vietQr.confirmVerification(tenant, branch, transfer);
        vietQr.confirmVerification(tenant, branch, transfer);
        org.mockito.Mockito.verify(sqlScope, org.mockito.Mockito.times(2)).bindTenant(tenant);
        assertThat(call(branch, jwt, settings(ACCOUNT, true, null)).statusCode()).isEqualTo(200);
        assertThat(call(branch, jwt, settings(ACCOUNT, false, "rotated-for-test")).statusCode()).isEqualTo(200);
        assertThatThrownBy(() -> vietQr.verifyToken(tenant, branch, bearer)).isInstanceOf(ResponseStatusException.class);
    }

    private String ciphertext(UUID tenantId, UUID branchId) {
        return jdbc.queryForObject("""
                SELECT webhook_secret_ciphertext FROM branch_payment_settings
                WHERE tenant_id = ? AND branch_id = ?
                """, String.class, tenantId, branchId);
    }

    private String token(UUID actorId, UUID tenantId, String role) throws Exception {
        when(verification.verify(anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new Decision("fixture", "fixture", 1000));
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .subject(actorId.toString())
                .issuer(jwtProperties.getIssuer())
                .expirationTime(Date.from(Instant.now().plusSeconds(60)))
                .claim("tenant_id", tenantId.toString())
                .claim("role", role)
                .claim("security_revision", 0L)
                .build();
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.RS256), claims);
        jwt.sign(new RSASSASigner(keys.getPrivateKey()));
        return jwt.serialize();
    }

    private HttpResponse<String> call(UUID branchId, String token, String body) throws Exception {
        HttpRequest.Builder request = HttpRequest.newBuilder(
                URI.create("http://127.0.0.1:" + port + "/api/v1/auth/branches/" + branchId + "/payment-settings"))
                .timeout(Duration.ofSeconds(5))
                .header("Authorization", "Bearer " + token);
        if (body != null) {
            request.header("Content-Type", "application/json").PUT(HttpRequest.BodyPublishers.ofString(body));
        }
        return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String settings(String account, boolean enabled, String secret) {
        String secretJson = secret == null ? "null" : "\"" + secret + "\"";
        return """
                {"cashEnabled":true,"vietQrEnabled":%s,"cardEnabled":false,"walletEnabled":true,
                "vatRate":8.00,"bankBin":"970436","accountNumber":"%s","accountName":"Test account","webhookSecret":%s}
                """.formatted(enabled, account, secretJson);
    }
}
