package com.bf.table.mapper;

import com.bf.table.dto.response.AreaResponse;
import com.bf.table.dto.response.DiningTableResponse;
import com.bf.table.entity.Area;
import com.bf.table.entity.DiningTable;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;
import org.mapstruct.Named;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Mapper(componentModel = "spring")
public interface TableMapper {

    @Mapping(target = "areaId", source = "area.id")
    @Mapping(target = "areaName", source = "area.areaName")
    @Mapping(target = "occupiedMinutes", source = "occupiedAt", qualifiedByName = "calculateOccupiedMinutes")
    @Mapping(target = "isLocked", constant = "false")
    @Mapping(target = "lockedBy", ignore = true)
    DiningTableResponse toTableResponse(DiningTable table);

    List<DiningTableResponse> toTableResponseList(List<DiningTable> tables);

    @Mapping(target = "availableCount", ignore = true)
    @Mapping(target = "totalCount", ignore = true)
    @Mapping(target = "tables", ignore = true)
    AreaResponse toAreaResponse(Area area);

    List<AreaResponse> toAreaResponseList(List<Area> areas);

    @Named("calculateOccupiedMinutes")
    default Long calculateOccupiedMinutes(Instant occupiedAt) {
        if (occupiedAt == null) {
            return 0L;
        }
        long minutes = Duration.between(occupiedAt, Instant.now()).toMinutes();
        return Math.max(0L, minutes);
    }
}
