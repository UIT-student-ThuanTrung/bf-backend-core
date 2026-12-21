package com.bf.ai.sales;

import com.bf.ai.sales.SalesQuestions.Metric;
import com.bf.ai.sales.SalesQuestions.Point;
import com.bf.ai.sales.SalesQuestions.Result;
import com.bf.ai.sales.SalesQuestions.Scope;
import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.text.NumberFormat;
import java.time.Duration;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.server.ResponseStatusException;

@Component
public class SalesFacts {
    record Row(String dimension, String label, String detail, long units, BigDecimal amount) {}

    record Summary(UUID tenantId, UUID branchId, List<Row> rows) {}

    record Report(boolean success, Summary data) {}

    private final RestClient gateway;

    public SalesFacts(@Value("${ai.sales.gateway:http://localhost:8080}") String base) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(10));
        gateway = RestClient.builder().baseUrl(base).requestFactory(factory).build();
    }

    List<Row> read(Scope scope, String token, LocalDate from, LocalDate to) {
        try {
            var response = gateway.get().uri("/api/v1/orders/sales-report?from={from}&to={to}", from, to)
                    .headers(headers -> headers.setBearerAuth(token)).retrieve().body(Report.class);
            return verify(scope, response);
        } catch (RestClientException e) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
    }

    static List<Row> verify(Scope scope, Report report) {
        if (report == null || !report.success() || report.data() == null || report.data().rows() == null
                || !scope.tenant().equals(report.data().tenantId()) || !scope.branch().equals(report.data().branchId())
                || report.data().rows().size() > 5000) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY);
        }
        return report.data().rows();
    }

    static Result answer(Metric metric, int limit, List<Row> rows) {
        var money = NumberFormat.getIntegerInstance(Locale.forLanguageTag("vi-VN"));
        if (metric == Metric.TOP) {
            var points = rows.stream().filter(r -> "ITEM".equals(r.dimension()))
                    .sorted(Comparator.comparingLong(Row::units).reversed().thenComparing(Row::label))
                    .limit(limit).map(r -> new Point(r.detail().isBlank() ? "Món chưa có tên" : r.detail(), r.units())).toList();
            return new Result("Món bán chạy theo số lượng", "món", points.isEmpty() ? "Không có dữ liệu món."
                    : points.getFirst().label() + " · " + money.format(points.getFirst().value()) + " món", points);
        }
        String label = switch (metric) {
            case REVENUE -> "Doanh thu sau hoàn";
            case CASH -> "Đã thu tiền mặt trước hoàn";
            case UNITS -> "Số món bán trên đơn đã thu tiền";
            case REFUND -> "Hoàn tiền theo kỳ bán";
            case DISCOUNT -> "Giảm giá đã áp dụng";
            default -> throw new IllegalArgumentException();
        };
        String unit = metric == Metric.UNITS ? "món" : "đ";
        long value = 0;
        for (Row row : rows) {
            long delta = switch (metric) {
                case REVENUE -> switch (row.dimension()) {
                    case "DAY" -> row.amount().longValueExact();
                    case "REFUND" -> row.amount().negate().longValueExact();
                    default -> 0;
                };
                case UNITS -> "ITEM".equals(row.dimension()) ? row.units() : 0;
                case CASH -> "METHOD".equals(row.dimension()) && "CASH".equals(row.label())
                        ? row.amount().longValueExact() : 0;
                default -> metric.name().equals(row.dimension()) ? row.amount().longValueExact() : 0;
            };
            value = Math.addExact(value, delta);
        }
        return new Result(label, unit, money.format(value) + " " + unit, List.of(new Point(label, value)));
    }
}
