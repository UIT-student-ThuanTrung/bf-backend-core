package com.bf.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.ai.api.OcrPocController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

@SpringBootTest
class AiServiceApplicationTest {

    @Autowired
    private OcrPocController controller;

    @Test
    void contextLoads() {
        assertThat(controller).isNotNull();
    }
}
