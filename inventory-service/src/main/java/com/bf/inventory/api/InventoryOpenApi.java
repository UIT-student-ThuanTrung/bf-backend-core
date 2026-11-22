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
        return new OpenAPI().info(new Info().title("BF Inventory UC-08 UC-29 UC-30 UC-31 US-18 Policy P1").version("1.5.0")
            .description("Inventory catalog, opening stock, manual purchase drafts and confirmation, scoped PIN approvals, receipt correction, current balances and XLSX exports. ApiResponse envelope; If-Match protects draft edits and initial confirmation. Price warnings above 20%, separate manager PIN approval above 50%, configurable per tenant. Free lines require a reason and participate in weighted average. Receipt confirmation commits stock and an outbox or supplier debt atomically; financialStatus reports asynchronous Cashflow delivery. Corrections with paid/settled financials, locked periods, official invoices or unsupported outgoing/cross-branch valuation histories fail closed pending separate reconciliation. Auth approval and internal Cashflow APIs have separate exports."))
            .servers(List.of(new Server().url("/")))
            .components(new Components().addSecuritySchemes("gatewayBearer",new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
            .addSecurityItem(new SecurityRequirement().addList("gatewayBearer"));
    }
}
