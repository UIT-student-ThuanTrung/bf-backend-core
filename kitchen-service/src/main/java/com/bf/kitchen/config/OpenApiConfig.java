package com.bf.kitchen.config;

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

    @Value("${server.port:8086}")
    private String serverPort;

    @Bean
    public OpenAPI customOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Kitchen Service API")
                        .version("1.0.0")
                        .description("Microservice for kitchen preparation areas, dish routing, printer/KDS configurations and display operations (US-39, EP04).")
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
                                .description("Direct Kitchen Service Instance")
                ));
    }
}
