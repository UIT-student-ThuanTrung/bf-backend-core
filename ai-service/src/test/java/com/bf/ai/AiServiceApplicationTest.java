package com.bf.ai;

import static org.assertj.core.api.Assertions.assertThat;

import com.bf.ai.controller.OcrPocController;
import com.bf.ai.controller.BillOcrController;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;

@SpringBootTest
@ActiveProfiles("local")
class AiServiceApplicationTest {

    @Autowired
    private BillOcrController controller;

    @Autowired
    private OcrPocController pocController;

    @Test
    void contextLoads() {
        assertThat(controller).isNotNull();
        assertThat(pocController).isNotNull();
    }
}
