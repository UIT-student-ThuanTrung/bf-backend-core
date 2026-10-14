package com.bf.catalog.service;

import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.entity.enums.ProductStatus;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class ProductService {

    private final Map<Long, ProductResponse> productRepository = new ConcurrentHashMap<>();

    public ProductService() {
        productRepository.put(1L, new ProductResponse(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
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
        productRepository.put(2L, new ProductResponse(
                UUID.randomUUID(),
                UUID.randomUUID(),
                UUID.randomUUID(),
                "Bánh Mì",
                "SP-BANHMI",
                "Bánh Mì Thịt Nướng",
                new BigDecimal("35000.0"),
                "Ổ",
                null,
                null,
                false,
                ProductStatus.ACTIVE,
                Instant.now(),
                Instant.now()
        ));
    }

    public ProductResponse getProductById(Long id) {
        ProductResponse product = productRepository.get(id);
        if (product == null) {
            throw new IllegalArgumentException("Product not found with id: " + id);
        }
        return product;
    }
}

