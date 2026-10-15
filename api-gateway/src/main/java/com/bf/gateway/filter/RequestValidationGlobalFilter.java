package com.bf.gateway.filter;

import com.bf.gateway.filter.dto.ErrorResponse;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.cloud.gateway.filter.GatewayFilterChain;
import org.springframework.cloud.gateway.filter.GlobalFilter;
import org.springframework.core.Ordered;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.http.server.reactive.ServerHttpResponse;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

@Slf4j
@Component
@RequiredArgsConstructor
public class RequestValidationGlobalFilter implements GlobalFilter, Ordered {

    private static final long MAX_CONTENT_LENGTH_BYTES = 10L * 1024L * 1024L; // 10MB
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, GatewayFilterChain chain) {
        ServerHttpRequest request = exchange.getRequest();
        String path = request.getURI().getPath();

        // 1. Kiểm tra tấn công Path Traversal
        if (path.contains("..") || path.contains("//")) {
            log.warn("[VALIDATION] Blocked path traversal attempt: {}", path);
            return writeErrorResponse(exchange, HttpStatus.BAD_REQUEST, "Malformed request path: Path traversal is not allowed", path);
        }

        // 2. Kiểm tra Header Malicious Patterns (XSS, Injection, CRLF)
        HttpHeaders headers = request.getHeaders();
        for (String headerName : headers.headerNames()) {
            for (String value : headers.getOrEmpty(headerName)) {
                String lower = value.toLowerCase();
                if (value.contains("\r") || value.contains("\n")
                        || lower.contains("<script>")
                        || lower.contains("javascript:")
                        || lower.contains("' or '1'='1")) {
                    log.warn("[VALIDATION] Blocked malicious pattern in header '{}': {}", headerName, value);
                    return writeErrorResponse(exchange, HttpStatus.BAD_REQUEST, "Malformed header detected: Illegal characters or malicious pattern", path);
                }
            }
        }

        // 3. Kiểm tra Client bị chặn (Blacklist header)
        if ("true".equalsIgnoreCase(headers.getFirst("X-Blocked-Client"))) {
            log.warn("[VALIDATION] Blocked request from blocked client identifier at path: {}", path);
            return writeErrorResponse(exchange, HttpStatus.FORBIDDEN, "Access denied: Client identifier has been blocked", path);
        }

        // 4. Kiểm tra kích thước Request (Content-Length)
        long contentLength = headers.getContentLength();
        if (contentLength > MAX_CONTENT_LENGTH_BYTES) {
            log.warn("[VALIDATION] Payload too large: {} bytes (max: {} bytes)", contentLength, MAX_CONTENT_LENGTH_BYTES);
            return writeErrorResponse(exchange, HttpStatus.CONTENT_TOO_LARGE, "Payload exceeds maximum allowable size of 10MB", path);
        }

        // 5. Kiểm tra Content-Type bắt buộc cho các method mang body (POST, PUT, PATCH)
        HttpMethod method = request.getMethod();
        if (HttpMethod.POST.equals(method) || HttpMethod.PUT.equals(method) || HttpMethod.PATCH.equals(method)) {
            boolean hasBody = contentLength > 0 || headers.getFirst(HttpHeaders.TRANSFER_ENCODING) != null;
            MediaType contentType = headers.getContentType();

            if (hasBody && contentType == null) {
                log.warn("[VALIDATION] Missing Content-Type for mutating method {} on {}", method, path);
                return writeErrorResponse(exchange, HttpStatus.BAD_REQUEST, "Content-Type header is required for requests containing a body", path);
            }
        }

        return chain.filter(exchange);
    }

    private Mono<Void> writeErrorResponse(ServerWebExchange exchange, HttpStatus status, String message, String path) {
        ServerHttpResponse response = exchange.getResponse();
        response.setStatusCode(status);
        response.getHeaders().setContentType(MediaType.APPLICATION_JSON);

        ErrorResponse errorResponse = ErrorResponse.of(status.value(), status.getReasonPhrase(), message, path);
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(errorResponse);
        } catch (JsonProcessingException e) {
            bytes = ("{\"status\":" + status.value() + ",\"error\":\"" + status.getReasonPhrase() + "\",\"message\":\"" + message + "\"}").getBytes(StandardCharsets.UTF_8);
        }

        DataBuffer buffer = response.bufferFactory().wrap(bytes);
        return response.writeWith(Mono.just(buffer));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 1;
    }
}
