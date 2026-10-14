package com.bf.catalog.mapper;

import com.bf.catalog.dto.response.CategoryResponse;
import com.bf.catalog.entity.Category;
import org.mapstruct.Mapper;

import java.util.List;

@Mapper(componentModel = "spring")
public interface CategoryMapper {

    CategoryResponse toResponse(Category category);

    List<CategoryResponse> toResponseList(List<Category> categories);
}
