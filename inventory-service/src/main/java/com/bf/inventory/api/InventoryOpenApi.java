package com.bf.inventory.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import java.util.List;

@Configuration
public class InventoryOpenApi {
    @Bean OpenAPI inventoryApi() {
        return new OpenAPI().info(new Info().title("BF Inventory US-40 and US-45").version("1.1.0")
            .description("US-40 / UC-08 and US-45 / UC-30. Inventory endpoints routed through Gateway. This export covers Inventory only, not other platform services. Opening stock is in base units and creates an immutable receipt. Duplicate names return a warning (409); acknowledge with allowDuplicateName. PATCH requires If-Match from the detail ETag. Stock queries and XLSX exports use the current verified branch; movementId is a decimal string. Manual receiving UC-29 is not implemented by this export."))
            .servers(List.of(new Server().url("/")))
            .components(new Components().addSecuritySchemes("gatewayBearer",new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
            .addSecurityItem(new SecurityRequirement().addList("gatewayBearer"));
    }
}
