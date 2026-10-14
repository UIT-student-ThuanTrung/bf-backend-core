package com.bf.catalog;

import com.bf.catalog.controller.ProductController;
import com.bf.catalog.service.ProductService;
import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.enums.ProductStatus;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.UUID;

public abstract class BaseContractTest {

    @BeforeEach
    public void setup() {
        ProductService productService = Mockito.mock(ProductService.class);

        Mockito.when(productService.getProductById(1L))
                .thenReturn(new ProductResponse(
                        UUID.fromString("00000000-0000-0000-0000-000000000001"),
                        UUID.fromString("00000000-0000-0000-0000-000000000001"),
                        UUID.fromString("00000000-0000-0000-0000-000000000001"),
                        "Phở",
                        "SP-PHOBO",
                        "Special Pho Bo",
                        new BigDecimal("65000.0"),
                        "Tô",
                        null,
                        null,
                        false,
                        ProductStatus.ACTIVE,
                        Instant.now(),
                        Instant.now()
                ));

        ProductController productController = new ProductController(productService);
        RestAssuredMockMvc.standaloneSetup(productController);
    }
}
