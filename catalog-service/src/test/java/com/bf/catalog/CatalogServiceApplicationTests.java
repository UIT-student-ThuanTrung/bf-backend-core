package com.bf.catalog;

import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
@Disabled("Requires running PostgreSQL Docker container (docker-compose up -d catalog_db)")
class CatalogServiceApplicationTests {

    @Test
    void contextLoads() {
    }
}
