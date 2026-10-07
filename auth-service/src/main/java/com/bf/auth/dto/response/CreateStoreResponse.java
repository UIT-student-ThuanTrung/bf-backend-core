package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateStoreResponse {

    private UUID tenantId;
    private String tenantCode;
    private String storeName;
    private TenantStatus tenantStatus;

    private UUID ownerId;
    private String username;
    private String email;
    private String fullName;
    private String roleCode;
    private UserStatus userStatus;

    private Instant createdAt;
    private String message;
}
