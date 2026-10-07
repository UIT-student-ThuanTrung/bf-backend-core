package com.bf.auth.mapper;

import com.bf.auth.dto.request.CreateStoreRequest;
import com.bf.auth.dto.request.RegisterAccountRequest;
import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import com.bf.auth.entity.enums.TenantStatus;
import com.bf.auth.entity.enums.UserStatus;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring", imports = {UserStatus.class, TenantStatus.class})
public interface TenantRegistrationMapper {

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "tenantId", ignore = true)
    @Mapping(target = "username", source = "request.email")
    @Mapping(target = "email", source = "request.email")
    @Mapping(target = "phone", source = "request.phone")
    @Mapping(target = "fullName", source = "request.fullName")
    @Mapping(target = "passwordHash", ignore = true)
    @Mapping(target = "roleCode", ignore = true)
    @Mapping(target = "status", expression = "java(UserStatus.PENDING_STORE)")
    @Mapping(target = "createdAt", ignore = true)
    User toUserEntity(RegisterAccountRequest request);

    @Mapping(target = "userId", source = "user.id")
    @Mapping(target = "fullName", source = "user.fullName")
    @Mapping(target = "phone", source = "user.phone")
    @Mapping(target = "email", source = "user.email")
    @Mapping(target = "status", source = "user.status")
    @Mapping(target = "createdAt", source = "user.createdAt")
    @Mapping(target = "message", source = "message")
    RegisterAccountResponse toRegisterAccountResponse(User user, String message);

    @Mapping(target = "id", ignore = true)
    @Mapping(target = "tenantCode", expression = "java(request.tenantCode().toLowerCase().trim())")
    @Mapping(target = "tenantName", expression = "java(request.storeName().trim())")
    @Mapping(target = "status", expression = "java(TenantStatus.ACTIVE)")
    @Mapping(target = "createdAt", ignore = true)
    Tenant toTenantEntity(CreateStoreRequest request);

    @Mapping(target = "tenantId", source = "tenant.id")
    @Mapping(target = "tenantCode", source = "tenant.tenantCode")
    @Mapping(target = "storeName", source = "tenant.tenantName")
    @Mapping(target = "tenantStatus", source = "tenant.status")
    @Mapping(target = "ownerId", source = "user.id")
    @Mapping(target = "username", source = "user.username")
    @Mapping(target = "email", source = "user.email")
    @Mapping(target = "fullName", source = "user.fullName")
    @Mapping(target = "roleCode", source = "user.roleCode")
    @Mapping(target = "userStatus", source = "user.status")
    @Mapping(target = "createdAt", source = "tenant.createdAt")
    @Mapping(target = "message", source = "message")
    CreateStoreResponse toCreateStoreResponse(Tenant tenant, User user, String message);
}
