package com.bf.auth.service.impl;

import com.bf.auth.dto.request.ResolveTenantRequest;
import com.bf.auth.dto.response.TenantInfoResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.auth.mapper.TenantMapper;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.service.TenantResolutionService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
@Slf4j
public class TenantResolutionServiceImpl implements TenantResolutionService {

    private final TenantRepository tenantRepository;
    private final TenantMapper tenantMapper;

    @Override
    @Transactional(readOnly = true)
    public TenantInfoResponse resolveTenant(ResolveTenantRequest request) {
        String normalizedCode = request.tenantCode().toLowerCase().trim();
        log.info("Resolving tenant with code: {}", normalizedCode);

        Tenant tenant = tenantRepository.findByTenantCode(normalizedCode)
                .orElseThrow(() -> new ResourceNotFoundException("Store not found with code: " + request.tenantCode()));

        if (tenant.getStatus() != TenantStatus.ACTIVE) {
            throw new BadRequestException("Store '" + tenant.getTenantName() + "' is temporarily inactive or suspended");
        }

        return tenantMapper.toTenantInfoResponse(tenant);
    }
}
