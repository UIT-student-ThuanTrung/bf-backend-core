package com.bf.catalog.mapper;

import com.bf.catalog.dto.response.ProductResponse;
import com.bf.catalog.dto.response.ProductVariantResponse;
import com.bf.catalog.entity.Product;
import com.bf.catalog.entity.ProductVariant;
import org.mapstruct.Mapper;
import org.mapstruct.Mapping;

import java.util.Collections;
import java.util.List;

@Mapper(componentModel = "spring")
public interface ProductMapper {

    @Mapping(target = "categoryId", source = "product.category.id")
    @Mapping(target = "categoryName", source = "product.category.categoryName")
    @Mapping(target = "isTopping", source = "product.isTopping")
    @Mapping(target = "variants", source = "variants")
    ProductResponse toResponse(Product product, List<ProductVariantResponse> variants);

    default ProductResponse toResponse(Product product) {
        return toResponse(product, Collections.emptyList());
    }

    default ProductVariantResponse toVariantResponse(ProductVariant variant) {
        if (variant == null) {
            return null;
        }
        return new ProductVariantResponse(
                variant.getId(),
                variant.getSizeCode(),
                variant.getSizeName(),
                variant.getBasePrice(),
                variant.getSortOrder(),
                variant.isActive()
        );
    }

    default List<ProductVariantResponse> toVariantResponseList(List<ProductVariant> variants) {
        if (variants == null) {
            return Collections.emptyList();
        }
        return variants.stream()
                .map(this::toVariantResponse)
                .toList();
    }
}
