package com.bf.kitchen.mapper;

import com.bf.kitchen.dto.response.StaffAssignmentResponse;
import com.bf.kitchen.entity.StaffPrepAreaAssignment;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;

@Mapper(componentModel = "spring")
public interface StaffAssignmentMapper {

    @Mapping(target = "prepAreaId", source = "prepArea.id")
    @Mapping(target = "prepAreaCode", source = "prepArea.areaCode")
    @Mapping(target = "prepAreaName", source = "prepArea.areaName")
    StaffAssignmentResponse toResponse(StaffPrepAreaAssignment assignment);

    List<StaffAssignmentResponse> toResponseList(List<StaffPrepAreaAssignment> assignments);
}
