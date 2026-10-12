package com.bf.auth.mapper;

import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.User;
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
public class StaffMapperImpl implements StaffMapper {

    @Override
    public StaffResponse toStaffResponse(User user) {
        if ( user == null ) {
            return null;
        }

        UUID userId = null;
        UUID tenantId = null;
        String username = null;
        String fullName = null;
        String roleCode = null;
        UserStatus status = null;
        Instant createdAt = null;

        userId = user.getId();
        tenantId = user.getTenantId();
        username = user.getUsername();
        fullName = user.getFullName();
        roleCode = user.getRoleCode();
        status = user.getStatus();
        createdAt = user.getCreatedAt();

        StaffResponse staffResponse = new StaffResponse( userId, tenantId, username, fullName, roleCode, status, createdAt );

        return staffResponse;
    }
}
