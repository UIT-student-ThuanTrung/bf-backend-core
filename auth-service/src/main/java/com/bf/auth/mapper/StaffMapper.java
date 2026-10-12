package com.bf.auth.mapper;

import com.bf.auth.dto.response.StaffLoginResponse;
import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.User;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface StaffMapper {

    @Mapping(target = "userId", source = "user.id")
    StaffResponse toStaffResponse(User user);

    @Mapping(target = "userId", source = "user.id")
    @Mapping(target = "authenticatedAt", expression = "java(java.time.Instant.now())")
    @Mapping(target = "accessToken", source = "accessToken")
    @Mapping(target = "tokenType", source = "tokenType")
    @Mapping(target = "expiresIn", source = "expiresIn")
    StaffLoginResponse toStaffLoginResponse(User user, String accessToken, String tokenType, Long expiresIn);
}
