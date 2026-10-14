package com.bf.catalog;

import com.bf.catalog.controller.ProductController;
import com.bf.catalog.dto.options.OptionsConfig;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.enums.ProductStatus;
import com.bf.catalog.service.ProductService;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

public abstract class BaseContractTest {

    @BeforeEach
    public void setup() {
        ProductService productService = Mockito.mock(ProductService.class);

        UUID tenantId = UUID.fromString("e27bb998-7c2b-4c71-a7a3-e857f2a35349");
        UUID productId = UUID.fromString("f5a6b7c8-7c2b-4c71-a7a3-e857f2a35344");
        UUID categoryId = UUID.fromString("c0a80123-7c2b-4c71-a7a3-e857f2a35301");

        ProductResponse mockProduct = new ProductResponse(
                productId,
                tenantId,
                categoryId,
                "Trà Sữa",
                "SP-TRASUATAC",
                "Trà sữa Tắc",
                new BigDecimal("35000.0"),
                "Ly",
                "https://cdn.example.com/images/tra-sua-tac.jpg",
                new OptionsConfig(null, null, null, null, null, true),
                false,
                ProductStatus.ACTIVE,
                Instant.now(),
                Instant.now()
        );

        Mockito.when(productService.getProductById(tenantId, productId))
                .thenReturn(mockProduct);

        ProductController productController = new ProductController(productService);
        RestAssuredMockMvc.mockMvc(
                MockMvcBuilders.standaloneSetup(productController)
                        .defaultRequest(get("/").header("X-Tenant-Id", "e27bb998-7c2b-4c71-a7a3-e857f2a35349"))
                        .build()
        );
    }
}
