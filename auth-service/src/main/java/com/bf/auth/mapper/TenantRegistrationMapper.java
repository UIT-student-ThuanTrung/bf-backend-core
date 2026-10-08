package com.bf.auth.mapper;

import com.bf.auth.dto.response.CreateStoreResponse;
import com.bf.auth.dto.response.RegisterAccountResponse;
import com.bf.auth.entity.Tenant;
import com.bf.auth.entity.User;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface TenantRegistrationMapper {

    @Mapping(target = "userId", source = "user.id")
    @Mapping(target = "fullName", source = "user.fullName")
    @Mapping(target = "phone", source = "user.phone")
    @Mapping(target = "email", source = "user.email")
    @Mapping(target = "status", source = "user.status")
    @Mapping(target = "createdAt", source = "user.createdAt")
    @Mapping(target = "message", source = "message")
    RegisterAccountResponse toRegisterAccountResponse(User user, String message);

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
