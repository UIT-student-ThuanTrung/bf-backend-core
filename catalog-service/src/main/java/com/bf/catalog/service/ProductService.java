package com.bf.catalog.service;

import com.bf.catalog.dto.response.ProductResponse;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ProductService {

    private final Map<Long, ProductResponse> productRepository = new ConcurrentHashMap<>();

    public ProductService() {
        productRepository.put(1L, ProductResponse.builder()
                .id(1L)
                .name("Special Pho Bo")
                .price(new BigDecimal("65000.0"))
                .status("AVAILABLE")
                .description("Traditional Vietnamese beef noodle soup")
                .build());
        productRepository.put(2L, ProductResponse.builder()
                .id(2L)
                .name("Bánh Mì Thịt Nướng")
                .price(new BigDecimal("35000.0"))
                .status("AVAILABLE")
                .description("Crispy baguette with grilled pork and herbs")
                .build());
    }

    public ProductResponse getProductById(Long id) {
        ProductResponse product = productRepository.get(id);
        if (product == null) {
            throw new IllegalArgumentException("Product not found with id: " + id);
        }
        return product;
    }
}

