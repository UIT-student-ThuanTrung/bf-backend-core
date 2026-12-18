package com.bf.gateway.filter;

import static org.assertj.core.api.Assertions.assertThat;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;

class CorrelationIdGlobalFilterTest {
    @ParameterizedTest
    @ValueSource(ints = {403, 404, 200})
    void preservesResponseAndDoesNotExposeRejectedResource(int status) {
        var exchange = MockServerWebExchange.from(MockServerHttpRequest
                .get("/api/v1/orders/private-id?key=private-query")
                .header("X-Request-Id", "client-supplied")
                .header("Authorization", "Bearer private-credential"));
        var logger = (Logger) LoggerFactory.getLogger(CorrelationIdGlobalFilter.class);
        var events = new ListAppender<ILoggingEvent>();
        events.start();
        logger.addAppender(events);
        try {
            new CorrelationIdGlobalFilter().filter(exchange, next -> {
                next.getResponse().setStatusCode(HttpStatus.valueOf(status));
                return next.getResponse().setComplete();
            }).block();
            assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.valueOf(status));
            assertThat(exchange.getResponse().getHeaders().getFirst("X-Request-Id")).isEqualTo("client-supplied");
            var warnings = events.list.stream().filter(event -> event.getLevel() == Level.WARN).toList();
            if (status == 200) {
                assertThat(warnings).isEmpty();
            } else {
                assertThat(warnings).hasSize(1);
                assertThat(warnings.getFirst().getFormattedMessage())
                        .contains("status=" + status, "method=GET", "request=" + exchange.getRequest().getId())
                        .doesNotContain("private-id", "private-query", "private-credential", "client-supplied");
            }
        } finally {
            logger.detachAppender(events);
            events.stop();
        }
    }
}
