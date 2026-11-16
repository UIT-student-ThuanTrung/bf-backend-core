package com.bf.table.mapper;

import com.bf.table.dto.response.AreaResponse;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.entity.Area;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.List;

@Mapper(componentModel = "spring")
public interface AreaMapper {

    @Mapping(target = "availableCount", constant = "0L")
    @Mapping(target = "totalCount", constant = "0L")
    @Mapping(target = "tables", expression = "java(java.util.List.of())")
    AreaResponse toResponse(Area area);

    @Mapping(target = "id", source = "area.id")
    @Mapping(target = "tenantId", source = "area.tenantId")
    @Mapping(target = "branchId", source = "area.branchId")
    @Mapping(target = "areaCode", source = "area.areaCode")
    @Mapping(target = "areaName", source = "area.areaName")
    @Mapping(target = "sortOrder", source = "area.sortOrder")
    @Mapping(target = "availableCount", source = "availableCount")
    @Mapping(target = "totalCount", source = "totalCount")
    @Mapping(target = "tables", source = "tables")
    AreaResponse toResponse(Area area, Long availableCount, Long totalCount, List<DiningTableResponse> tables);

    List<AreaResponse> toResponseList(List<Area> areas);
}
