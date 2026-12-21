package com.bf.ai.sales;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public final class SalesQuestions {
    private SalesQuestions() {}

    public record Question(String question) {}

    public record Scope(UUID tenant, UUID branch, UUID owner) {
        String key() {
            return tenant + ":" + branch + ":" + owner;
        }
    }

    public enum Metric { REVENUE, CASH, TOP, UNITS, DISCOUNT, REFUND }

    public enum Period { TODAY, YESTERDAY, LAST_7, LAST_30, THIS_MONTH, LAST_MONTH }

    public record Plan(String status, List<Metric> metrics, Period period, int top) {}

    public record Point(String label, long value) {}

    public record Result(String criterion, String unit, String answer, List<Point> points) {}

    public record Answer(String question, Instant askedAt, String status, LocalDate from, LocalDate to,
                         String message, List<Result> results) {}
}
