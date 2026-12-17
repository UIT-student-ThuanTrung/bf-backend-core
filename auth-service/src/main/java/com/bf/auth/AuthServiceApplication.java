package com.bf.auth;

import com.bf.common.multitenancy.PostgresTenantTransaction;
import com.bf.common.multitenancy.TenantContextHolder;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.TransactionExecution;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class AuthServiceApplication {

    @Bean
    PostgresTenantTransaction authTenantTransaction(JdbcTemplate jdbc) {
        return new PostgresTenantTransaction(jdbc) {
            @Override
            public void afterBegin(TransactionExecution transaction, Throwable failure) {
                // Pre-admission checks must install the network deadline before their first SQL.
                // With no tenant the default is deny. Verification binds its signed subject itself.
                if (TenantContextHolder.getTenantId() != null) {
                    super.afterBegin(transaction, failure);
                }
            }
        };
    }

    public static void main(String[] args) {
        SpringApplication.run(AuthServiceApplication.class, args);
    }
}
