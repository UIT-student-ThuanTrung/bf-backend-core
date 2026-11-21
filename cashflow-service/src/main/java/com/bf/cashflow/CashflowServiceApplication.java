package com.bf.cashflow;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.servers.Server;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;

import java.util.List;

@SpringBootApplication
public class CashflowServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(CashflowServiceApplication.class, args);
    }

    @Bean
    OpenAPI cashflowOpenApi() {
        return new OpenAPI()
                .info(
                        new Info()
                                .title("BF Cashflow receipt expenses and Order payments")
                                .version("1.1.0"))
                .servers(List.of(new Server().url("/")));
    }
}
