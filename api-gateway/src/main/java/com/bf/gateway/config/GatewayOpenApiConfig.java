package com.bf.gateway.config;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Contact;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.info.License;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class GatewayOpenApiConfig {

    @Bean
    public OpenAPI gatewayOpenAPI() {
        return new OpenAPI()
                .info(new Info()
                        .title("Business Platform - Centralized API Gateway Documentation")
                        .version("1.0.0")
                        .description("Cổng thông tin tập trung Swagger UI cho toàn bộ hệ sinh thái Microservices. "
                                + "Chọn service tương ứng từ danh sách dropdown phía trên để khám phá API và test trực tiếp qua Gateway.")
                        .contact(new Contact()
                                .name("Business Platform Core Architecture Team")
                                .email("architect@bf.com"))
                        .license(new License()
                                .name("Apache 2.0")
                                .url("https://springdoc.org")));
    }
}

