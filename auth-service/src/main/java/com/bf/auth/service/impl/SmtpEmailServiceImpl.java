package com.bf.auth.service.impl;

import com.bf.auth.service.EmailService;

import jakarta.mail.Authenticator;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.PasswordAuthentication;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;

import org.springframework.context.annotation.Profile;
import org.springframework.core.env.Environment;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.time.Instant;
import java.util.Properties;

/** Explicit SMTP profile; configuration and provider credentials are supplied by deployment. */
@Service
@Profile("smtp")
public class SmtpEmailServiceImpl implements EmailService {
    private final Session session;
    private final String from;
    private final String resetUrl;

    public SmtpEmailServiceImpl(Environment environment) {
        String host = environment.getRequiredProperty("security.email.smtp.host");
        String username = environment.getRequiredProperty("security.email.smtp.username");
        String password = environment.getRequiredProperty("security.email.smtp.password");
        from = environment.getRequiredProperty("security.email.smtp.from");
        resetUrl = environment.getRequiredProperty("security.email.reset-url");
        URI uri = URI.create(resetUrl);
        if (!"https".equals(uri.getScheme())
                || uri.getHost() == null
                || uri.getQuery() != null
                || uri.getFragment() != null
                || uri.getUserInfo() != null) {
            throw new IllegalArgumentException(
                    "Password reset URL must be an HTTPS URL without query or fragment");
        }
        var properties = new Properties();
        properties.setProperty("mail.smtp.host", host);
        properties.setProperty(
                "mail.smtp.port", environment.getProperty("security.email.smtp.port", "587"));
        properties.setProperty("mail.smtp.auth", "true");
        properties.setProperty("mail.smtp.starttls.enable", "true");
        properties.setProperty("mail.smtp.starttls.required", "true");
        properties.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        properties.setProperty("mail.smtp.connectiontimeout", "5000");
        properties.setProperty("mail.smtp.timeout", "5000");
        properties.setProperty("mail.smtp.writetimeout", "5000");
        session =
                Session.getInstance(
                        properties,
                        new Authenticator() {
                            @Override
                            protected PasswordAuthentication getPasswordAuthentication() {
                                return new PasswordAuthentication(username, password);
                            }
                        });
    }

    @Override
    public void sendPasswordResetEmail(
            String toEmail, String recipientName, String rawToken, Instant expiresAt) {
        if (rawToken == null || !rawToken.matches("[A-Za-z0-9_-]{43}")) {
            throw new IllegalArgumentException("Invalid reset credential");
        }
        send(
                toEmail,
                "Đặt lại mật khẩu BF Platform",
                "Liên kết đặt lại mật khẩu: "
                        + resetUrl
                        + "?token="
                        + rawToken
                        + "\nHết hạn: "
                        + expiresAt
                        + "\nLiên kết chỉ được sử dụng một lần.");
    }

    @Override
    public void sendLoginLockoutEmail(String toEmail, String recipientName, Instant lockedUntil) {
        send(
                toEmail,
                "Tài khoản BF Platform tạm khóa đăng nhập",
                "Tài khoản tạm khóa do nhập sai mật khẩu nhiều lần.\nKhóa đến: "
                        + lockedUntil
                        + "\nBạn có thể dùng chức năng Quên mật khẩu nếu cần khôi phục truy cập.");
    }

    private void send(String recipient, String subject, String body) {
        try {
            var message = new MimeMessage(session);
            message.setFrom(new InternetAddress(from, true));
            message.setRecipient(Message.RecipientType.TO, new InternetAddress(recipient, true));
            message.setSubject(subject, "UTF-8");
            message.setText(body, "UTF-8");
            Transport.send(message);
        } catch (MessagingException failure) {
            // The provider exception can contain recipients or SMTP authentication diagnostics.
            throw new IllegalStateException("Email delivery failed");
        }
    }
}
