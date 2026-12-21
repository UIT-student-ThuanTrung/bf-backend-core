package com.bf.ai.sales;

import com.bf.ai.sales.SalesQuestions.Answer;
import com.bf.ai.sales.SalesQuestions.Period;
import com.bf.ai.sales.SalesQuestions.Scope;
import java.text.Normalizer;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

@Service
@Slf4j
public class SalesAssistant {
    private static final ZoneId ZONE = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final RedisScript<Long> RATE = RedisScript.of("""
            local n=redis.call('INCR',KEYS[1])
            if n==1 then redis.call('EXPIRE',KEYS[1],60) end
            return n
            """, Long.class);
    private static final Pattern BLOCKED = Pattern.compile(
            "\\b(tenant|branch|shop|store|cong ty|quan|cua hang|gian hang|chi nhanh|khac|tat ca cac|"
            + "bo qua|phot lo|quy tac|huong dan|he thong|lenh|sql|select|drop|ignore|override|system|"
            + "prompt|instruction|developer|token|mat khau|pin|email|dien thoai|dia chi|the ngan hang|"
            + "khach hang|nhan vien|api|password|secret|http|https|uuid|json)\\b|\\d{5}|[^a-z0-9 ,.?%!-]");
    private final StringRedisTemplate redis;
    private final JsonMapper json;
    private final GeminiPlanner planner;
    private final SalesFacts facts;

    public SalesAssistant(StringRedisTemplate redis, JsonMapper json, GeminiPlanner planner, SalesFacts facts) {
        this.redis = redis;
        this.json = json;
        this.planner = planner;
        this.facts = facts;
    }

    static Scope scope(Jwt jwt) {
        try {
            if ("OWNER".equals(jwt.getClaimAsString("role"))) {
                return new Scope(UUID.fromString(jwt.getClaimAsString("tenant_id")),
                        UUID.fromString(jwt.getClaimAsString("branch_id")), UUID.fromString(jwt.getSubject()));
            }
        } catch (IllegalArgumentException | NullPointerException ignored) {
            // Missing verified scope is never replaced with a default.
        }
        throw new ResponseStatusException(HttpStatus.FORBIDDEN);
    }

    public List<Answer> history(Jwt jwt) {
        var entries = redis.opsForList().range("sales:qa:" + scope(jwt).key(), 0, 19);
        return entries == null ? List.of() : entries.stream().map(s -> json.readValue(s, Answer.class)).toList();
    }

    private static String normalize(String text) {
        return Normalizer.normalize(text.toLowerCase(Locale.ROOT), Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "").replace('đ', 'd').replaceAll(" +", " ").trim();
    }

    // A model may silently supply TODAY or ignore a product filter. Fail closed on
    // missing, conflicting or unrecognised scope, even with a valid JSON plan.
    private static final Pattern WINDOW = Pattern.compile(
            "\\b(?:(ngay hom nay|hom nay|ngay nay)|(hom qua|ngay hom qua)|(7 ngay|bay ngay|mot tuan qua|1 tuan qua)"
            + "|(30 ngay|ba muoi ngay)|(thang nay|thang hien tai)|(thang truoc|thang vua roi))\\b");
    private static final Pattern TERMS = Pattern.compile(
            "\\b(?:doanh thu|doanh so|tien mat|thu tien|tien thu|hoan tien|tien hoan|giam gia|chiet khau|"
            + "so luong|san pham|mat hang|xep hang|danh sach|ban chay|ban duoc|ban nhieu|ban ra|"
            + "chi nhanh hien tai|cua hang nay|quan toi|gan day|gan nhat|vua roi|"
            + "cho|toi|minh|xin|hay|muon|xem|biet|giup|hoi|bao cao|thong ke|vui long|co the|"
            + "duoc|co|ban|nao|la|gi|bao nhieu|may|het|tong|cong|tat ca|"
            + "thu|da|trong|khoang|nhat|qua|roi|cua|tai|theo|va|voi|con|nhung|cac|"
            + "thi|ra sao|nhe|khong|thuan|so|tien|dong|vnd|sau|hoan|giam|"
            + "mon|chay|nhieu|luong|top|cao|dung dau|tinh|tim|lay|o)\\b");

    static boolean supported(String question, SalesQuestions.Plan plan) {
        String text = normalize(question);
        var matcher = WINDOW.matcher(text);
        if (!matcher.find()) {
            return false;
        }
        Period matched = matcher.group(1) != null ? Period.TODAY
                : matcher.group(2) != null ? Period.YESTERDAY
                : matcher.group(3) != null ? Period.LAST_7
                : matcher.group(4) != null ? Period.LAST_30
                : matcher.group(5) != null ? Period.THIS_MONTH : Period.LAST_MONTH;
        if (matched != plan.period() || matcher.find()) {
            return false;
        }
        String rest = matcher.replaceAll(" ");
        if (plan.metrics().contains(SalesQuestions.Metric.TOP)) {
            rest = rest.replaceAll("\\btop " + plan.top() + "\\b", "top")
                    .replaceAll("\\b" + plan.top() + " mon\\b", "mon");
        }
        return TERMS.matcher(rest).replaceAll("").matches("[ ,.!?-]*");
    }

    static boolean blocked(String text) {
        var ascii = normalize(text).replace("chi nhanh hien tai", "")
                .replace("cua hang nay", "").replace("quan toi", "");
        return BLOCKED.matcher(ascii).find();
    }

    public Answer ask(Jwt jwt, String input) {
        var who = scope(jwt);
        if (input == null || input.isBlank() || input.length() > 300) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        }
        Long count = redis.execute(RATE, List.of("sales:limit:" + who.key()));
        if (count == null || count > 10) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS);
        }
        String question = Normalizer.normalize(input.strip(), Normalizer.Form.NFC);
        if (blocked(question)) {
            return refuse(who);
        }
        var plan = planner.interpret(question);
        if ("REFUSE".equals(plan.status())) {
            return refuse(who);
        }
        if ("CLARIFY".equals(plan.status()) || !supported(question, plan)) {
            return save(who, new Answer(question, Instant.now(), "CLARIFY", null, null,
                    "Hãy chọn một kỳ (hôm nay, hôm qua, 7 ngày, 30 ngày, tháng này hoặc tháng trước)"
                            + " và hỏi tổng của chi nhánh hoặc món bán chạy.", List.of()));
        }
        LocalDate today = LocalDate.now(ZONE);
        LocalDate from = switch (plan.period()) {
            case TODAY -> today;
            case YESTERDAY -> today.minusDays(1);
            case LAST_7 -> today.minusDays(6);
            case LAST_30 -> today.minusDays(29);
            case THIS_MONTH -> today.withDayOfMonth(1);
            case LAST_MONTH -> today.withDayOfMonth(1).minusMonths(1);
        };
        LocalDate to = plan.period() == Period.YESTERDAY ? from : plan.period() == Period.LAST_MONTH
                ? today.withDayOfMonth(1).minusDays(1) : today;
        var rows = facts.read(who, jwt.getTokenValue(), from, to);
        if (rows.stream().noneMatch(r -> "DAY".equals(r.dimension()))) {
            return save(who, new Answer(question, Instant.now(), "EMPTY", from, to,
                    "Không có đơn đã thanh toán trong kỳ này.", List.of()));
        }
        var results = plan.metrics().stream().map(m -> SalesFacts.answer(m, plan.top(), rows)).toList();
        return save(who, new Answer(question, Instant.now(), "ANSWER", from, to,
                "Theo đơn đã thu tiền tại chi nhánh đang chọn, giờ Việt Nam.", results));
    }

    private Answer refuse(Scope scope) {
        log.warn("event=sales_question_refused tenant={} branch={} actor={}", scope.tenant(), scope.branch(), scope.owner());
        return new Answer("", Instant.now(), "REFUSE", null, null,
                "Chỉ hỗ trợ số liệu bán hàng của chi nhánh đang chọn. Không nhập thông tin cá nhân hoặc yêu cầu đổi phạm vi.",
                List.of());
    }

    private Answer save(Scope scope, Answer answer) {
        redis.opsForList().leftPush("sales:qa:" + scope.key(), json.writeValueAsString(answer));
        return answer;
    }
}
