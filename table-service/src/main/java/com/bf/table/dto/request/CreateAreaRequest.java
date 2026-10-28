package com.bf.table.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record CreateAreaRequest(
        @NotBlank(message = "Mã khu vực không được để trống")
        @Size(max = 30, message = "Mã khu vực tối đa 30 ký tự")
        String areaCode,

        @NotBlank(message = "Tên khu vực không được để trống")
        @Size(max = 100, message = "Tên khu vực tối đa 100 ký tự")
        String areaName,

        Integer sortOrder
) {
}
