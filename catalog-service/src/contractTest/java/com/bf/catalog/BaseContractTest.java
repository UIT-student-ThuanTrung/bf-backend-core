package com.bf.catalog;

import com.bf.catalog.controller.ProductController;
import com.bf.catalog.dto.ProductResponse;
import com.bf.catalog.service.ProductService;
import io.restassured.module.mockmvc.RestAssuredMockMvc;
import org.junit.jupiter.api.BeforeEach;
import org.mockito.Mockito;

import java.math.BigDecimal;

public abstract class BaseContractTest {

    @BeforeEach
    public void setup() {
        ProductService productService = Mockito.mock(ProductService.class);

        Mockito.when(productService.getProductById(1L))
                .thenReturn(ProductResponse.builder()
                        .id(1L)
                        .name("Special Pho Bo")
                        .price(new BigDecimal("65000.0"))
                        .status("AVAILABLE")
                        .description("Traditional Vietnamese beef noodle soup")
                        .build());

        ProductController productController = new ProductController(productService);
        RestAssuredMockMvc.standaloneSetup(productController);
    }
}
