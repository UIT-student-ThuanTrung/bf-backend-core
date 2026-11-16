package com.bf.order;

import com.bf.common.config.CommonAutoConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** US-08 Order business APIs on the US-19 scoped JDBC foundation. */
@org.springframework.scheduling.annotation.EnableScheduling
@SpringBootApplication(exclude = CommonAutoConfiguration.class)
public class OrderServiceApplication {
    public static void main(String[] args) {
        SpringApplication.run(OrderServiceApplication.class, args);
    }
}
