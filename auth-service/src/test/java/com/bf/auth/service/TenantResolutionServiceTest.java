package com.bf.auth.service;

import com.bf.auth.dto.request.ResolveTenantRequest;
import com.bf.auth.dto.response.TenantInfoResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.auth.mapper.TenantMapper;
import com.bf.auth.repository.TenantRepository;
import com.bf.auth.service.impl.TenantResolutionServiceImpl;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mapstruct.factory.Mappers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class TenantResolutionServiceTest {

    @Mock
    private TenantRepository tenantRepository;

    @Spy
    private TenantMapper tenantMapper = Mappers.getMapper(TenantMapper.class);

    @InjectMocks
    private TenantResolutionServiceImpl tenantResolutionService;

    private UUID sampleTenantId;
    private Tenant activeTenant;

    @BeforeEach
    void setUp() {
        sampleTenantId = UUID.randomUUID();
        activeTenant = Tenant.builder()
                .id(sampleTenantId)
                .tenantCode("trasuatac")
                .tenantName("Trà Sữa Tắc 1986")
                .status(TenantStatus.ACTIVE)
                .createdAt(Instant.now())
                .build();
    }

    @Test
    @DisplayName("Should resolve active tenant successfully when valid tenant code is provided")
    void resolveTenant_Success() {
        ResolveTenantRequest request = new ResolveTenantRequest("trasuatac");
        when(tenantRepository.findByTenantCode("trasuatac")).thenReturn(Optional.of(activeTenant));

        TenantInfoResponse response = tenantResolutionService.resolveTenant(request);

        assertThat(response).isNotNull();
        assertThat(response.tenantId()).isEqualTo(sampleTenantId);
        assertThat(response.tenantCode()).isEqualTo("trasuatac");
        assertThat(response.tenantName()).isEqualTo("Trà Sữa Tắc 1986");
        assertThat(response.status()).isEqualTo(TenantStatus.ACTIVE);

        verify(tenantRepository, times(1)).findByTenantCode("trasuatac");
    }

    @Test
    @DisplayName("Should normalize uppercase and whitespace characters in tenant code before searching")
    void resolveTenant_CaseInsensitiveAndTrimmed() {
        ResolveTenantRequest request = new ResolveTenantRequest("  TraSuaTac  ");
        when(tenantRepository.findByTenantCode("trasuatac")).thenReturn(Optional.of(activeTenant));

        TenantInfoResponse response = tenantResolutionService.resolveTenant(request);

        assertThat(response).isNotNull();
        assertThat(response.tenantId()).isEqualTo(sampleTenantId);
        assertThat(response.tenantCode()).isEqualTo("trasuatac");
        verify(tenantRepository, times(1)).findByTenantCode("trasuatac");
    }

    @Test
    @DisplayName("Should throw ResourceNotFoundException when tenant code does not exist")
    void resolveTenant_NotFound() {
        ResolveTenantRequest request = new ResolveTenantRequest("khong-ton-tai");
        when(tenantRepository.findByTenantCode("khong-ton-tai")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> tenantResolutionService.resolveTenant(request))
                .isInstanceOf(ResourceNotFoundException.class)
                .hasMessageContaining("Store not found with code: khong-ton-tai");

        verify(tenantRepository, times(1)).findByTenantCode("khong-ton-tai");
    }

    @Test
    @DisplayName("Should throw BadRequestException when store status is INACTIVE")
    void resolveTenant_StoreInactive() {
        ResolveTenantRequest request = new ResolveTenantRequest("trasuatac");
        Tenant inactiveTenant = Tenant.builder()
                .id(sampleTenantId)
                .tenantCode("trasuatac")
                .tenantName("Trà Sữa Tắc 1986")
                .status(TenantStatus.INACTIVE)
                .build();

        when(tenantRepository.findByTenantCode("trasuatac")).thenReturn(Optional.of(inactiveTenant));

        assertThatThrownBy(() -> tenantResolutionService.resolveTenant(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("is temporarily inactive or suspended");

        verify(tenantRepository, times(1)).findByTenantCode("trasuatac");
    }

    @Test
    @DisplayName("Should throw BadRequestException when store status is SUSPENDED")
    void resolveTenant_StoreSuspended() {
        ResolveTenantRequest request = new ResolveTenantRequest("trasuatac");
        Tenant suspendedTenant = Tenant.builder()
                .id(sampleTenantId)
                .tenantCode("trasuatac")
                .tenantName("Trà Sữa Tắc 1986")
                .status(TenantStatus.SUSPENDED)
                .build();

        when(tenantRepository.findByTenantCode("trasuatac")).thenReturn(Optional.of(suspendedTenant));

        assertThatThrownBy(() -> tenantResolutionService.resolveTenant(request))
                .isInstanceOf(BadRequestException.class)
                .hasMessageContaining("is temporarily inactive or suspended");

        verify(tenantRepository, times(1)).findByTenantCode("trasuatac");
    }
}
