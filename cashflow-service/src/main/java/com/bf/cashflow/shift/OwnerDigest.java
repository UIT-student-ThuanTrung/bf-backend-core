package com.bf.cashflow.shift;

import com.bf.cashflow.cashbook.CashbookApi.Scope;
import com.bf.common.dto.ApiResponse;
import com.bf.common.multitenancy.TenantContextHolder;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Properties;
import java.util.UUID;

/** Single opt-in demo mailbox. No production transport or client-supplied recipient. */
@RestController
@EnableScheduling
@RequestMapping("/api/v1/cashbook/owner-digest")
public class OwnerDigest {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private final Settlement settlement;
    private final Scope target;
    private final int port;
    private Schedule schedule = new Schedule(false, false, "21:00");
    private LocalDate sent;
    private LocalDate pending;
    private LocalDate alerted;

    public record Schedule(@NotNull Boolean daily, @NotNull Boolean alerts,
            @NotNull @Pattern(regexp = "([01][0-9]|2[0-3]):[0-5][0-9]") String time) {}

    public OwnerDigest(Settlement settlement, Environment env,
            @Value("${cashflow.demo-digest.scope:}") String scope,
            @Value("${cashflow.demo-digest.smtp-port:0}") int port) {
        this.settlement = settlement;
        this.port = port;
        if (scope.isBlank() || port < 1024 || port > 65535
                || !env.acceptsProfiles(Profiles.of("(demo | test) & !prod & !production"))) {
            target = null;
        } else {
            String[] ids = scope.split(":", -1);
            if (ids.length != 3) {
                throw new IllegalArgumentException("Expected tenant:branch:owner");
            }
            target = new Scope(UUID.fromString(ids[0]), UUID.fromString(ids[1]), UUID.fromString(ids[2]));
        }
    }

    private void requireOwner(Authentication auth) {
        if (auth.getAuthorities().stream().noneMatch(role -> "ROLE_OWNER".equals(role.getAuthority()))
                || target == null || !target.tenant().equals(TenantContextHolder.getTenantId())
                || !target.branch().equals(TenantContextHolder.getBranchId())
                || !target.actor().toString().equals(auth.getName())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
    }

    @GetMapping
    public synchronized ApiResponse<Schedule> ownerDigestSchedule(Authentication auth) {
        requireOwner(auth);
        return ApiResponse.success(schedule);
    }

    @PostMapping
    public synchronized ApiResponse<Schedule> saveOwnerDigest(Authentication auth, @RequestBody @Valid Schedule input) {
        requireOwner(auth);
        schedule = input;
        return ApiResponse.success(input);
    }

    @Scheduled(fixedDelayString = "${cashflow.demo-digest.interval-ms:30000}")
    public synchronized void tick() throws MessagingException {
        if (target == null || (!schedule.daily() && !schedule.alerts())) {
            return;
        }
        var now = ZonedDateTime.now(ZONE);
        var day = now.toLocalDate();
        var summary = summarize(day, settlement.list(target));
        if (schedule.alerts() && summary.largeVariance() && !day.equals(alerted)) {
            send("Cảnh báo chênh lệch két", day + " · Có ca lệch từ 500.000 đồng.");
            alerted = day;
        }
        if (!schedule.daily() || now.toLocalTime().isBefore(LocalTime.parse(schedule.time()))
                || day.equals(sent) || (summary.open() && day.equals(pending))) {
            return;
        }
        send("Báo cáo cuối ngày " + day, summary.text());
        if (summary.open()) {
            pending = day;
        } else {
            sent = day;
        }
    }

    record Summary(boolean open, boolean largeVariance, String text) {}

    static Summary summarize(LocalDate day, List<Settlement.BranchShift> shifts) {
        long gross = 0;
        long refunds = 0;
        long orders = 0;
        boolean open = false;
        boolean large = false;
        for (var shift : shifts) {
            var s = shift.statement();
            if ("OPEN".equals(shift.status()) || "VARIANCE_REVIEW".equals(shift.status())) {
                open = true;
            }
            if (s == null || !day.equals(s.countedAt().atZone(ZONE).toLocalDate())) {
                continue;
            }
            large |= Math.abs(Long.parseLong(s.variance())) >= 500000;
            if ("CLOSED".equals(shift.status()) || "LOCKED".equals(shift.status())) {
                gross += Long.parseLong(s.cash()) + Long.parseLong(s.card())
                        + Long.parseLong(s.vietqr()) + Long.parseLong(s.other());
                refunds += Long.parseLong(s.refunds());
                orders += s.orders();
            }
        }
        String status = open ? "Chưa chốt hết ca" : "Đã chốt";
        return new Summary(open, large, status + " · Các ca đã chốt trong ngày " + day
                + " · Số đơn " + orders + " · Đã thu " + gross + " VND · Đã hoàn " + refunds + " VND");
    }

    private void send(String subject, String text) throws MessagingException {
        var props = new Properties();
        props.setProperty("mail.smtp.host", "127.0.0.1");
        props.setProperty("mail.smtp.port", Integer.toString(port));
        props.setProperty("mail.smtp.connectiontimeout", "3000");
        props.setProperty("mail.smtp.timeout", "3000");
        props.setProperty("mail.smtp.writetimeout", "3000");
        var mail = new MimeMessage(Session.getInstance(props));
        mail.setFrom(new InternetAddress("reports@example.invalid"));
        mail.setRecipient(Message.RecipientType.TO, new InternetAddress(target.actor() + "@example.invalid"));
        mail.setSubject(subject, "UTF-8");
        mail.setText(text, "UTF-8");
        Transport.send(mail);
    }
}
