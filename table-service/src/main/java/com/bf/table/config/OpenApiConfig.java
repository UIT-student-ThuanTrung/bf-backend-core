package com.bf.table.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;

@Configuration
public class OpenApiConfig {

    @Value("${server.port:8085}")
    private String serverPort;

    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Table Service API")
                        .version("1.0.0")
                        .description("Microservice for managing table layouts, areas, and real-time table status synchronization (US-07).")
                        .contact(new Contact()
                                .name("Business Platform Engineering Team")
                                .email("engineering@bf.com"))
                        .license(new License()
                                .name("Apache 2.0")
                                .url("https://springdoc.org")))
                .servers(List.of(
                        new Server()
                                .url("/")
                                .description("Relative Gateway / Direct Root"),
                        new Server()
                                .url("http://localhost:8080")
                                .description("Central API Gateway"),
                        new Server()
                                .url("http://localhost:" + serverPort)
                                .description("Direct Table Service Instance")
                ));
    }
}
