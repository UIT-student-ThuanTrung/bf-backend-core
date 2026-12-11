package com.bf.gateway.controller;

import com.bf.common.dto.request.VietQrTransfer;
import com.bf.common.dto.response.VietQrToken;
import com.bf.gateway.dto.response.VietQrCallbackResponse;
import com.bf.gateway.service.VietQrGatewayService;
import io.swagger.v3.oas.annotations.Hidden;
import jakarta.validation.Valid;
import java.net.InetSocketAddress;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

@Hidden
@RestController
@RequestMapping("/vietqr/{tenant}/{branch}")
@RequiredArgsConstructor
public class VietQrGatewayController {
    private final VietQrGatewayService service;

    @PostMapping("/api/token_generate")
    public Mono<ResponseEntity<VietQrToken>> token(@PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            ServerHttpRequest request) {
        InetSocketAddress remote = request.getRemoteAddress();
        String client = remote == null ? "unknown" : remote.getHostString();
        return service.token(tenant, branch, authorization, client)
                .map(token -> ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(token));
    }

    @PostMapping(value = "/bank/api/transaction-sync", consumes = MediaType.APPLICATION_JSON_VALUE)
    public Mono<ResponseEntity<VietQrCallbackResponse>> receive(@PathVariable UUID tenant, @PathVariable UUID branch,
            @RequestHeader(value = HttpHeaders.AUTHORIZATION, defaultValue = "") String authorization,
            @Valid @RequestBody VietQrTransfer transfer) {
        return service.receive(tenant, branch, authorization, transfer).map(ResponseEntity::ok);
    }
}
