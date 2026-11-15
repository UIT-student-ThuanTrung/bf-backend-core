package com.bf.order.persistence;

import org.flywaydb.core.api.configuration.FluentConfiguration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.flyway.autoconfigure.FlywayConfigurationCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class OrderPersistenceConfiguration {
    @Bean
    ApplicationRunner verifyOrderRuntimeRole(OrderDatabaseRoleGuard guard, OrderSchemaGuard schema) {
        return arguments -> { guard.verify(); schema.verify(); };
    }

    @Bean
    public FlywayConfigurationCustomizer requireSeparateMigrator(
            @Value("${spring.datasource.username}") String runtimeUser,
            @Value("${spring.flyway.url:}") String migrationUrl,
            @Value("${spring.flyway.user:}") String migrationUser,
            @Value("${spring.flyway.password:}") String migrationPassword) {
        return (FluentConfiguration config) -> {
            if (migrationUrl.isBlank() || migrationUser.isBlank() || migrationPassword.isBlank()
                    || runtimeUser.equals(migrationUser)) {
                throw new IllegalStateException("Explicit separate Order migration credentials required when Flyway is enabled");
            }
        };
    }
}
