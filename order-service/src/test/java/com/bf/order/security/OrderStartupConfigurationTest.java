package com.bf.order.security;

import com.bf.order.persistence.OrderPersistenceConfiguration;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class OrderStartupConfigurationTest {
    @Test void blankGatewaySecretFailsBeforeBuildingAFilterChain(){
        var http=mock(HttpSecurity.class);
        assertThatThrownBy(()->new OrderSecurity().orderChain(http," ")).isInstanceOf(IllegalArgumentException.class);
        verifyNoInteractions(http);
    }

    @Test void enabledFlywayRequiresExplicitDifferentMigrator(){
        var settings=new OrderPersistenceConfiguration();
        assertThatThrownBy(()->settings.requireSeparateMigrator("runtime","","","").customize(Flyway.configure()))
            .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(()->settings.requireSeparateMigrator("runtime","jdbc:postgresql://unused/order","runtime","qa-only").customize(Flyway.configure()))
            .isInstanceOf(IllegalStateException.class);
        assertThatCode(()->settings.requireSeparateMigrator("runtime","jdbc:postgresql://unused/order","migrator","qa-only").customize(Flyway.configure()))
            .doesNotThrowAnyException();
    }
}
