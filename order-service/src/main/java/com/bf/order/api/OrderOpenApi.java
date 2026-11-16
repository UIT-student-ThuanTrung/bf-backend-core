package com.bf.order.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.*;
import org.springframework.context.annotation.*;
import java.util.List;

@Configuration
public class OrderOpenApi {
    @Bean OpenAPI orderApiDocument() {
        return new OpenAPI().info(new Info().title("BF Order US-08").version("1.0.0")
                .description("Order API. Owner integrations pending; 202 means locally committed delivery pending, not Kitchen/print completion. Totals cover menu items; payment, fees and invoice issuance are not implemented."))
                .servers(List.of(new io.swagger.v3.oas.models.servers.Server().url("/")))
                .components(new io.swagger.v3.oas.models.Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .security(List.of(new SecurityRequirement().addList("bearerAuth")));
    }
}
