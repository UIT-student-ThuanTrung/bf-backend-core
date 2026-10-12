package com.bf.auth.mapper;

import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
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
public class TenantRegistrationMapperImpl implements TenantRegistrationMapper {

    @Override
    public RegisterAccountResponse toRegisterAccountResponse(User user) {
        if ( user == null ) {
            return null;
        }

        UUID userId = null;
        String fullName = null;
        String phone = null;
        String email = null;
        UserStatus status = null;
        Instant createdAt = null;

        userId = user.getId();
        fullName = user.getFullName();
        phone = user.getPhone();
        email = user.getEmail();
        status = user.getStatus();
        createdAt = user.getCreatedAt();

        RegisterAccountResponse registerAccountResponse = new RegisterAccountResponse( userId, fullName, phone, email, status, createdAt );

        return registerAccountResponse;
    }

    @Override
    public CreateStoreResponse toCreateStoreResponse(Tenant tenant, User user) {
        if ( tenant == null && user == null ) {
            return null;
        }

        UUID tenantId = null;
        String tenantCode = null;
        String storeName = null;
        TenantStatus tenantStatus = null;
        Instant createdAt = null;
        if ( tenant != null ) {
            tenantId = tenant.getId();
            tenantCode = tenant.getTenantCode();
            storeName = tenant.getTenantName();
            tenantStatus = tenant.getStatus();
            createdAt = tenant.getCreatedAt();
        }
        UUID ownerId = null;
        String username = null;
        String email = null;
        String fullName = null;
        String roleCode = null;
        UserStatus userStatus = null;
        if ( user != null ) {
            ownerId = user.getId();
            username = user.getUsername();
            email = user.getEmail();
            fullName = user.getFullName();
            roleCode = user.getRoleCode();
            userStatus = user.getStatus();
        }

        CreateStoreResponse createStoreResponse = new CreateStoreResponse( tenantId, tenantCode, storeName, tenantStatus, ownerId, username, email, fullName, roleCode, userStatus, createdAt );

        return createStoreResponse;
    }
}
