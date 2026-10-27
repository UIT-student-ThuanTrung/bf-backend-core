package com.bf.auth.dto.projection;

import com.bf.auth.entity.enums.SubscriptionPlan;

public interface PlanCountProjection {
    SubscriptionPlan getPlan();
    Long getCount();
}

