package com.bf.auth.dto.response;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;

import java.util.List;

@Schema(description = "Đối tượng phản hồi phân trang chuẩn hóa cho Portal")
public record PageResponse<T>(
        @Schema(description = "Danh sách bản ghi của trang hiện tại")
        List<T> content,

        @Schema(description = "Số thứ tự trang (0-indexed)", example = "0")
        int pageNumber,

        @Schema(description = "Kích thước trang", example = "20")
        int pageSize,

        @Schema(description = "Tổng số bản ghi", example = "150")
        long totalElements,

        @Schema(description = "Tổng số trang", example = "8")
        int totalPages,

        @Schema(description = "Có phải trang đầu tiên không", example = "true")
        boolean isFirst,

        @Schema(description = "Có phải trang cuối cùng không", example = "false")
        boolean isLast
) {
    public static <T> PageResponse<T> from(Page<T> page) {
        return new PageResponse<>(
                page.getContent(),
                page.getNumber(),
                page.getSize(),
                page.getTotalElements(),
                page.getTotalPages(),
                page.isFirst(),
                page.isLast()
        );
    }
}
