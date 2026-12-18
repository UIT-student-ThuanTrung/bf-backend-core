package com.bf.auth.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class VietQrInternalSecurityConfig {
    private static final String ROOT = "/internal/v1/vietqr/*/*";

    private static final String BANK_HUB = "/internal/v1/bank-hub/ipn";

    @Bean
    @Order(2)
    SecurityFilterChain vietQrInternalChain(HttpSecurity http) throws Exception {
        // The controller checks the dedicated service secret before handling any VietQR operation.
        return http.securityMatcher(ROOT + "/**", BANK_HUB)
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(access -> access
                        .requestMatchers(HttpMethod.POST, ROOT + "/issue", ROOT + "/validate",
                                ROOT + "/generate", ROOT + "/lookup", ROOT + "/confirm-verification",
                                ROOT + "/sepay-webhook", BANK_HUB).permitAll()
                        .anyRequest().denyAll())
                .build();
    }
}
