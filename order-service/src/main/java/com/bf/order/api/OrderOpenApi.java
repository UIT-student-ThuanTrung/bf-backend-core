package com.bf.order.api;

import io.swagger.v3.oas.models.Components;
import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.media.ObjectSchema;
import io.swagger.v3.oas.models.media.Schema;
import io.swagger.v3.oas.models.media.StringSchema;
import io.swagger.v3.oas.models.security.SecurityRequirement;
import io.swagger.v3.oas.models.security.SecurityScheme;
import io.swagger.v3.oas.models.servers.Server;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.List;
import java.util.Set;

@Configuration
public class OrderOpenApi {
    @Bean
    OpenApiCustomizer orderCreateVariants() {
        return api -> {
            var create = api.getComponents().getSchemas().get("Create");
            if (create == null) return;
            var dine = new ObjectSchema();
            var dineType = new StringSchema();
            dineType.setEnum(List.of("DINE_IN"));
            dine.addProperty("orderType", dineType);
            dine.addProperty("tableId", new StringSchema().format("uuid"));
            dine.addRequiredItem("tableId");
            var takeaway = new ObjectSchema();
            var takeawayType = new StringSchema();
            takeawayType.setEnum(List.of("TAKEAWAY"));
            var pos = new StringSchema();
            pos.setEnum(List.of("POS"));
            var noTable = new Schema<>();
            noTable.setTypes(Set.of("null"));
            takeaway.addProperty("orderType", takeawayType);
            takeaway.addProperty("source", pos);
            takeaway.addProperty("tableId", noTable);
            takeaway.addRequiredItem("orderType");
            takeaway.addRequiredItem("source");
            create.setOneOf(List.of(dine, takeaway));
        };
    }

    @Bean
    OpenAPI orderApiDocument() {
        return new OpenAPI()
                .info(
                        new Info()
                                .title("BF Order US-08 / US-27 / per-payment Cashflow")
                                .version("1.2.0")
                                .description(
                                        "Order API. Each committed payment queues its own Cashflow"
                                            + " delivery, including partial payments. The first"
                                            + " completed payment locks financial edits; Kitchen"
                                            + " progress remains independent. 202 means locally"
                                            + " committed delivery pending, not Kitchen completion."
                                            + " Discount/fee authority, table lifecycle and other"
                                            + " core integration gates remain open; this is not"
                                            + " full Order acceptance or invoice issuance."))
                .servers(List.of(new Server().url("/")))
                .components(
                        new Components()
                                .addSecuritySchemes(
                                        "bearerAuth",
                                        new SecurityScheme()
                                                .type(SecurityScheme.Type.HTTP)
                                                .scheme("bearer")
                                                .bearerFormat("JWT")))
                .security(List.of(new SecurityRequirement().addList("bearerAuth")));
    }
}
