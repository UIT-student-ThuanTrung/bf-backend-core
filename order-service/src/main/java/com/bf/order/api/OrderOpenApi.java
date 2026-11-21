package com.bf.order.api;

import io.swagger.v3.oas.models.OpenAPI;
import io.swagger.v3.oas.models.info.Info;
import io.swagger.v3.oas.models.security.*;
import org.springframework.context.annotation.*;
import java.util.List;

@Configuration
public class OrderOpenApi {
    @Bean org.springdoc.core.customizers.OpenApiCustomizer orderCreateVariants() {
        return api -> {
            var create=api.getComponents().getSchemas().get("Create");
            if(create==null)return;
            var dine=new io.swagger.v3.oas.models.media.ObjectSchema();
            var dineType=new io.swagger.v3.oas.models.media.StringSchema();dineType.setEnum(List.of("DINE_IN"));
            dine.addProperty("orderType",dineType);
            dine.addProperty("tableId",new io.swagger.v3.oas.models.media.StringSchema().format("uuid"));dine.addRequiredItem("tableId");
            var takeaway=new io.swagger.v3.oas.models.media.ObjectSchema();
            var takeawayType=new io.swagger.v3.oas.models.media.StringSchema();takeawayType.setEnum(List.of("TAKEAWAY"));
            var pos=new io.swagger.v3.oas.models.media.StringSchema();pos.setEnum(List.of("POS"));
            var noTable=new io.swagger.v3.oas.models.media.Schema<>();noTable.setTypes(java.util.Set.of("null"));
            takeaway.addProperty("orderType",takeawayType);takeaway.addProperty("source",pos);takeaway.addProperty("tableId",noTable);
            takeaway.addRequiredItem("orderType");takeaway.addRequiredItem("source");
            create.setOneOf(List.of(dine,takeaway));
        };
    }
    @Bean OpenAPI orderApiDocument() {
        return new OpenAPI().info(new Info().title("BF Order US-08 / US-27 / per-payment Cashflow").version("1.2.0")
                .description("Order API. Each committed payment queues its own Cashflow delivery, including partial payments. The first completed payment locks financial edits; Kitchen progress remains independent. 202 means locally committed delivery pending, not Kitchen completion. Discount/fee authority, table lifecycle and other core integration gates remain open; this is not full Order acceptance or invoice issuance."))
                .servers(List.of(new io.swagger.v3.oas.models.servers.Server().url("/")))
                .components(new io.swagger.v3.oas.models.Components().addSecuritySchemes("bearerAuth",
                        new SecurityScheme().type(SecurityScheme.Type.HTTP).scheme("bearer").bearerFormat("JWT")))
                .security(List.of(new SecurityRequirement().addList("bearerAuth")));
    }
}
