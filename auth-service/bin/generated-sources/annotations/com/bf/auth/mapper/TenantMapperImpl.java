package com.bf.auth.mapper;

import com.bf.auth.dto.response.TenantInfoResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.enums.TenantStatus;
import java.time.Instant;
import java.util.UUID;
import javax.annotation.processing.Generated;
import org.springframework.stereotype.Component;

@Generated(
    value = "org.mapstruct.ap.MappingProcessor",
    date = "2026-10-12T09:49:33+0700",
    comments = "version: 1.6.0, compiler: Eclipse JDT (IDE) 3.46.100.v20260826-1225, environment: Java 21.0.12.1 (Eclipse Adoptium)"
)
@Component
public class TenantMapperImpl implements TenantMapper {

    @Override
    public TenantInfoResponse toTenantInfoResponse(Tenant tenant) {
        if ( tenant == null ) {
            return null;
        }

        UUID tenantId = null;
        String tenantCode = null;
        String tenantName = null;
        TenantStatus status = null;
        Instant createdAt = null;

        tenantId = tenant.getId();
        tenantCode = tenant.getTenantCode();
        tenantName = tenant.getTenantName();
        status = tenant.getStatus();
        createdAt = tenant.getCreatedAt();

        TenantInfoResponse tenantInfoResponse = new TenantInfoResponse( tenantId, tenantCode, tenantName, status, createdAt );

        return tenantInfoResponse;
    }
}
