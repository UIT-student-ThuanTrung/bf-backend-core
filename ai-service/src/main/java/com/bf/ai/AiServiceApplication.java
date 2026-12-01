package com.bf.ai;

import com.bf.ai.config.GeminiProperties;
import com.bf.ai.config.OcrImageProperties;
import com.bf.ai.config.OcrRolloutProperties;
import com.bf.common.config.CommonAutoConfiguration;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;

@SpringBootApplication(exclude = CommonAutoConfiguration.class)
@EnableConfigurationProperties({GeminiProperties.class, OcrImageProperties.class, OcrRolloutProperties.class})
public class AiServiceApplication {

    public static void main(String[] args) {
        SpringApplication.run(AiServiceApplication.class, args);
    }
}
