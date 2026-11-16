package com.bf.kitchen.mapper;

import com.bf.kitchen.dto.response.PrepAreaMappingResponse;
import com.bf.kitchen.entity.PrepAreaProductMapping;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;

@Mapper(componentModel = "spring")
public interface PrepAreaMappingMapper {

    @Mapping(target = "prepAreaId", source = "prepArea.id")
    @Mapping(target = "prepAreaName", source = "prepArea.areaName")
    PrepAreaMappingResponse toResponse(PrepAreaProductMapping mapping);

    List<PrepAreaMappingResponse> toResponseList(List<PrepAreaProductMapping> mappings);
}
