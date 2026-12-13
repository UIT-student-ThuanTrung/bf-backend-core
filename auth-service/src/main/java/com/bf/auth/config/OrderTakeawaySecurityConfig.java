package com.bf.auth.config;

import com.bf.auth.device.OrderTakeawayController;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration(proxyBeanMethods = false)
public class OrderTakeawaySecurityConfig {
    @Bean
    @Order(3)
    SecurityFilterChain orderTakeawayChain(HttpSecurity http) throws Exception {
        // Dedicated Order credential is mandatory in OrderTakeawayController.
        return http.securityMatcher(OrderTakeawayController.PATH)
                .csrf(AbstractHttpConfigurer::disable)
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(access -> access
                        .requestMatchers(HttpMethod.POST, OrderTakeawayController.PATH).permitAll()
                        .anyRequest().denyAll())
                .build();
    }
}
