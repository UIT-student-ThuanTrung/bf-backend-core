package com.bf.table.mapper;

import com.bf.table.dto.response.DiningTableResponse;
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

    @Mapping(target = "areaId", source = "table.area.id")
    @Mapping(target = "areaName", source = "table.area.areaName")
    @Mapping(target = "occupiedMinutes", source = "table.occupiedAt", qualifiedByName = "calculateOccupiedMinutes")
    @Mapping(target = "isLocked", source = "isLocked")
    @Mapping(target = "lockedBy", source = "lockedBy")
    DiningTableResponse toTableResponse(DiningTable table, Boolean isLocked, String lockedBy);

    List<DiningTableResponse> toTableResponseList(List<DiningTable> tables);

    @Named("calculateOccupiedMinutes")
    default Long calculateOccupiedMinutes(Instant occupiedAt) {
        if (occupiedAt == null) {
            return 0L;
        }
        long minutes = Duration.between(occupiedAt, Instant.now()).toMinutes();
        return Math.max(0L, minutes);
    }
}
