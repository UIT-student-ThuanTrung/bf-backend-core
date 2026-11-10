package com.bf.auth.dto.projection;

import com.bf.auth.entity.enums.TenantStatus;

public interface StatusCountProjection {
    TenantStatus getStatus();
    Long getCount();
}

