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
    @Mapping(target = "isAvailable", constant = "true")
    @Mapping(target = "unavailableReason", ignore = true)
    ProductResponse toResponse(Product product, List<ProductVariantResponse> variants);

    default ProductResponse toResponse(Product product) {
        return toResponse(product, Collections.emptyList());
    }

    default ProductResponse toResponseWithBranchStatus(Product product, List<ProductVariantResponse> variants,
                                                      boolean isAvailable, String unavailableReason) {
        if (product == null) {
            return null;
        }
        return new ProductResponse(
                product.getId(),
                product.getTenantId(),
                product.getCategory() != null ? product.getCategory().getId() : null,
                product.getCategory() != null ? product.getCategory().getCategoryName() : null,
                product.getProductCode(),
                product.getProductName(),
                product.getPrice(),
                product.getUnit(),
                product.getImageUrl(),
                variants != null ? variants : Collections.emptyList(),
                product.getIsTopping(),
                product.getStatus(),
                product.getCreatedAt(),
                product.getUpdatedAt(),
                isAvailable,
                unavailableReason
        );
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
