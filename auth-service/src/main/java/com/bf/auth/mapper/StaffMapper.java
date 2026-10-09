package com.bf.auth.mapper;

import com.bf.auth.dto.response.StaffResponse;
import com.bf.auth.entity.User;
import org.mapstruct.Mapper;

@Mapper(componentModel = "spring")
public interface StaffMapper {

    StaffResponse toStaffResponse(User user);
}
