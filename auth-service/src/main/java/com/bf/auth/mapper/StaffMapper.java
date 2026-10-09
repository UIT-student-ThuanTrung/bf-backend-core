package com.bf.auth.mapper;

import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.User;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

@Mapper(componentModel = "spring")
public interface StaffMapper {

    @Mapping(target = "userId", source = "user.id")
    StaffResponse toStaffResponse(User user);
}
