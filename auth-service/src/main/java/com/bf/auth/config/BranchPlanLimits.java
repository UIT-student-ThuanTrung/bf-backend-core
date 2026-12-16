package com.bf.auth.config;

import com.bf.auth.entity.enums.SubscriptionPlan;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Branch-creation policy only. Billing and existing branch access are independent. */
@Component
public class BranchPlanLimits {
    private final boolean enabled;
    private final Map<SubscriptionPlan, Integer> limits;

    public BranchPlanLimits(
            @Value("${auth.branch-plan-caps.enabled:false}") boolean enabled,
            @Value("${auth.branch-plan-caps.free-trial:2}") int freeTrial,
            @Value("${auth.branch-plan-caps.starter:3}") int starter,
            @Value("${auth.branch-plan-caps.growth:10}") int growth,
            @Value("${auth.branch-plan-caps.enterprise:50}") int enterprise) {
        if (enabled && (freeTrial < 1 || starter < 1 || growth < 1 || enterprise < 1)) {
            throw new IllegalArgumentException("Branch plan caps must be positive when enabled");
        }
        this.enabled = enabled;
        this.limits = Map.of(SubscriptionPlan.FREE_TRIAL, freeTrial, SubscriptionPlan.STARTER, starter,
                SubscriptionPlan.GROWTH, growth, SubscriptionPlan.ENTERPRISE, enterprise);
    }

    public boolean enabled() {
        return enabled;
    }

    public int limit(SubscriptionPlan plan) {
        return limits.get(plan);
    }
}
