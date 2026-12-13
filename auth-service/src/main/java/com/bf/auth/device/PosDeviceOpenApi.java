package com.bf.auth.device;

import io.swagger.v3.oas.models.media.ComposedSchema;
import io.swagger.v3.oas.models.media.Schema;

import org.springdoc.core.customizers.OpenApiCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Set;

/**
 * OAS 3.1 nullable references require a union, not a sibling nullable type intersected with $ref.
 */
@Configuration(proxyBeanMethods = false)
public class PosDeviceOpenApi {
    @Bean
    OpenApiCustomizer posDeviceOpenApiNullableReference() {
        return api -> {
            var schema = api.getComponents().getSchemas().get("PosDeviceContext");
            if (schema != null) {
                var union = new ComposedSchema();
                union.addAnyOfItem(new Schema<>().$ref("#/components/schemas/PosDevice"));
                union.addAnyOfItem(new Schema<>().types(Set.of("null")));
                schema.addProperty("device", union);
            }
        };
    }
}
