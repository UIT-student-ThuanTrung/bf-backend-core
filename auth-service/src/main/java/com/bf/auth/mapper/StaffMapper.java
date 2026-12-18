package com.bf.auth.mapper;

import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.User;

import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.time.Instant;

@Mapper(componentModel = "spring", imports = Instant.class)
public interface StaffMapper {

    @Mapping(target = "userId", source = "user.id")
    @Mapping(target = "pinLocked", constant = "false")
    @Mapping(target = "pinLockedUntil", ignore = true)
    StaffResponse toStaffResponse(User user);

    @Mapping(target = "userId", source = "user.id")
    @Mapping(target = "authenticatedAt", expression = "java(Instant.now())")
    @Mapping(target = "accessToken", source = "accessToken")
    @Mapping(target = "tokenType", source = "tokenType")
    @Mapping(target = "expiresIn", source = "expiresIn")
    @Mapping(target = "refreshToken", ignore = true)
    @Mapping(target = "refreshExpiresAt", ignore = true)
    StaffLoginResponse toStaffLoginResponse(
            User user, String accessToken, String tokenType, Long expiresIn);
}
