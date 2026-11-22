package com.bf.cashflow;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class CashflowSecurity {
    @Bean SecurityFilterChain cashflowChain(HttpSecurity http)throws Exception{
        return http.csrf(c->c.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a.requestMatchers(org.springframework.http.HttpMethod.GET,"/v3/api-docs","/v3/api-docs/**").permitAll()
                .requestMatchers("/error").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.POST,"/internal/receipt-expenses").permitAll()
                .requestMatchers(org.springframework.http.HttpMethod.POST,"/internal/cashflow/**").permitAll()
                .requestMatchers("/api/v1/shifts/**").permitAll()
                .anyRequest().denyAll()).build();
    }
}
