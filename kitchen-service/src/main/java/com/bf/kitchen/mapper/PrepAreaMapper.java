package com.bf.kitchen.mapper;

import com.bf.kitchen.dto.response.PrepAreaResponse;
import com.bf.kitchen.entity.PrepArea;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;

@Mapper(componentModel = "spring")
public interface PrepAreaMapper {

    @Mapping(target = "isDefault", expression = "java(prepArea.isDefault())")
    @Mapping(target = "isActive", expression = "java(prepArea.isActive())")
    @Mapping(target = "mappingCount", expression = "java(prepArea.getMappings() != null ? (long) prepArea.getMappings().size() : 0L)")
    PrepAreaResponse toResponse(PrepArea prepArea);

    List<PrepAreaResponse> toResponseList(List<PrepArea> prepAreas);
}
