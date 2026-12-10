package com.bf.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.bf.auth.service.impl.SmtpEmailServiceImpl;

import jakarta.mail.Session;
import jakarta.mail.internet.MimeMessage;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;
import org.springframework.test.util.ReflectionTestUtils;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.io.PrintWriter;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Properties;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManagerFactory;

class SmtpEmailServiceTest {
    @TempDir Path temporary;

    @Test
    void sendsResetAndLockoutMailThroughActualStartTlsSmtp() throws Exception {
        SSLContext tls = tlsContext();
        try (var listener = new ServerSocket(0, 2, InetAddress.getLoopbackAddress());
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var delivered =
                    executor.submit(
                            () -> {
                                List<MimeMessage> messages = new ArrayList<>();
                                for (int index = 0; index < 2; index++) {
                                    try (var socket = listener.accept()) {
                                        socket.setSoTimeout(5000);
                                        var reader = reader(socket.getInputStream());
                                        var writer = writer(socket.getOutputStream());
                                        writer.println("220 localhost owned SMTP fixture");
                                        assertThat(reader.readLine()).startsWith("EHLO ");
                                        writer.println("250-localhost\r\n250 STARTTLS");
                                        assertThat(reader.readLine()).isEqualTo("STARTTLS");
                                        writer.println("220 Ready for TLS");
                                        try (var secure =
                                                (SSLSocket)
                                                        tls.getSocketFactory()
                                                                .createSocket(
                                                                        socket,
                                                                        "localhost",
                                                                        listener.getLocalPort(),
                                                                        false)) {
                                            secure.setUseClientMode(false);
                                            secure.startHandshake();
                                            reader = reader(secure.getInputStream());
                                            writer = writer(secure.getOutputStream());
                                            assertThat(reader.readLine()).startsWith("EHLO ");
                                            writer.println("250-localhost\r\n250 AUTH PLAIN");
                                            assertThat(reader.readLine()).startsWith("AUTH PLAIN");
                                            writer.println("235 Authentication successful");
                                            assertThat(reader.readLine()).startsWith("MAIL FROM:");
                                            writer.println("250 Sender accepted");
                                            assertThat(reader.readLine())
                                                    .contains("owner@example.invalid");
                                            writer.println("250 Recipient accepted");
                                            assertThat(reader.readLine()).isEqualTo("DATA");
                                            writer.println("354 End with dot");
                                            var body = new StringBuilder();
                                            String line;
                                            while ((line = reader.readLine()) != null
                                                    && !line.equals(".")) {
                                                body.append(line).append("\r\n");
                                            }
                                            messages.add(
                                                    new MimeMessage(
                                                            Session.getInstance(new Properties()),
                                                            new ByteArrayInputStream(
                                                                    body.toString()
                                                                            .getBytes(
                                                                                    StandardCharsets
                                                                                            .UTF_8))));
                                            writer.println("250 Message accepted");
                                            assertThat(reader.readLine()).isEqualTo("QUIT");
                                            writer.println("221 Bye");
                                        }
                                    }
                                }
                                return messages;
                            });
            SmtpEmailServiceImpl service =
                    new SmtpEmailServiceImpl(environment(listener.getLocalPort()));
            Session session = (Session) ReflectionTestUtils.getField(service, "session");
            assertThat(session.getProperty("mail.smtp.starttls.required")).isEqualTo("true");
            assertThat(session.getProperty("mail.smtp.ssl.checkserveridentity")).isEqualTo("true");
            // Trust only the generated owned fixture certificate; production uses the JVM trust
            // store.
            session.getProperties().put("mail.smtp.ssl.socketFactory", tls.getSocketFactory());
            String token = new IdentityProofs().issue();
            Instant expiry = Instant.now().plusSeconds(1800);
            service.sendPasswordResetEmail("owner@example.invalid", "Owner", token, expiry);
            service.sendLoginLockoutEmail("owner@example.invalid", "Owner", expiry);

            var messages = delivered.get(15, TimeUnit.SECONDS);
            assertThat(messages).hasSize(2);
            assertThat(messages.getFirst().getContent().toString())
                    .contains(
                            "https://admin.example.invalid/reset?token=" + token,
                            expiry.toString());
            assertThat(messages.getLast().getContent().toString())
                    .contains(expiry.toString())
                    .doesNotContain(token);
        }
    }

    @Test
    void refusesSmtpDowngradeBeforeSendingAuthenticationOrRecoveryCredential() throws Exception {
        try (var listener = new ServerSocket(0, 1, InetAddress.getLoopbackAddress());
                var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var exchange =
                    executor.submit(
                            () -> {
                                try (var socket = listener.accept()) {
                                    socket.setSoTimeout(5000);
                                    var reader = reader(socket.getInputStream());
                                    var writer = writer(socket.getOutputStream());
                                    writer.println("220 localhost");
                                    assertThat(reader.readLine()).startsWith("EHLO ");
                                    writer.println("250 localhost");
                                    String following = reader.readLine();
                                    assertThat(following).isIn(null, "QUIT");
                                    if ("QUIT".equals(following)) {
                                        writer.println("221 Bye");
                                    }
                                }
                                return true;
                            });
            var service = new SmtpEmailServiceImpl(environment(listener.getLocalPort()));
            assertThatThrownBy(
                            () ->
                                    service.sendPasswordResetEmail(
                                            "owner@example.invalid",
                                            "Owner",
                                            new IdentityProofs().issue(),
                                            Instant.now().plusSeconds(1800)))
                    .isInstanceOf(IllegalStateException.class)
                    .hasMessage("Email delivery failed");
            assertThat(exchange.get(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    @Test
    void requiresExplicitProviderAndTrustedHttpsResetDestination() {
        assertThatThrownBy(() -> new SmtpEmailServiceImpl(new MockEnvironment()))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(
                        () ->
                                new SmtpEmailServiceImpl(
                                        environment(587)
                                                .withProperty(
                                                        "security.email.reset-url",
                                                        "http://untrusted.example/reset")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    private MockEnvironment environment(int port) {
        return new MockEnvironment()
                .withProperty("security.email.smtp.host", "localhost")
                .withProperty("security.email.smtp.port", Integer.toString(port))
                .withProperty("security.email.smtp.username", "owned-fixture")
                .withProperty("security.email.smtp.password", "test-only-generated-fixture-account")
                .withProperty("security.email.smtp.from", "bf@example.invalid")
                .withProperty("security.email.reset-url", "https://admin.example.invalid/reset");
    }

    private SSLContext tlsContext() throws Exception {
        Path store = temporary.resolve("smtp.p12");
        String password = new IdentityProofs().issue();
        var process =
                new ProcessBuilder(
                                Path.of(System.getProperty("java.home"), "bin", "keytool")
                                        .toString(),
                                "-genkeypair",
                                "-alias",
                                "fixture",
                                "-keyalg",
                                "RSA",
                                "-keysize",
                                "2048",
                                "-validity",
                                "1",
                                "-dname",
                                "CN=localhost",
                                "-ext",
                                "SAN=dns:localhost,ip:127.0.0.1",
                                "-storetype",
                                "PKCS12",
                                "-keystore",
                                store.toString(),
                                "-storepass",
                                password,
                                "-keypass",
                                password)
                        .redirectErrorStream(true)
                        .redirectOutput(temporary.resolve("keytool.log").toFile())
                        .start();
        assertThat(process.waitFor(15, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isZero();
        KeyStore keys = KeyStore.getInstance("PKCS12");
        try (var stream = Files.newInputStream(store)) {
            keys.load(stream, password.toCharArray());
        }
        var managers = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        managers.init(keys, password.toCharArray());
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(keys);
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(managers.getKeyManagers(), trust.getTrustManagers(), null);
        return context;
    }

    private static BufferedReader reader(InputStream stream) {
        return new BufferedReader(new InputStreamReader(stream, StandardCharsets.UTF_8));
    }

    private static PrintWriter writer(OutputStream stream) {
        return new PrintWriter(stream, true, StandardCharsets.UTF_8);
    }
}
