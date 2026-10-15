package com.bf.auth.mapper;

import com.bf.auth.dto.response.TenantInfoResponse;
import com.bf.auth.entity.Tenant;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface TenantMapper {

    @Mapping(target = "tenantId", source = "tenant.id")
    TenantInfoResponse toTenantInfoResponse(Tenant tenant);
}
