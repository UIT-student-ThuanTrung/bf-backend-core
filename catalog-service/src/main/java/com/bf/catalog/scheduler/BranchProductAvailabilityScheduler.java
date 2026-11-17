package com.bf.catalog.scheduler;

import com.bf.catalog.service.ProductService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@RequiredArgsConstructor
@Slf4j
public class BranchProductAvailabilityScheduler {

    private final ProductService productService;

    @Scheduled(cron = "${catalog.availability.auto-resume-cron:0 */5 * * * *}")
    public void scanAndAutoResumeExpiredDishes() {
        try {
            int resumedCount = productService.autoResumeExpiredSettings();
            if (resumedCount > 0) {
                log.info("[AUTO-RESUME CRON] Successfully resumed {} dishes across branches", resumedCount);
            }
        } catch (Exception ex) {
            log.error("[AUTO-RESUME CRON ERROR] Failed during scanning expired dishes: {}", ex.getMessage(), ex);
        }
    }
}
