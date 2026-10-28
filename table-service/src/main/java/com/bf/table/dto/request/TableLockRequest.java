package com.bf.table.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record TableLockRequest(
        @NotBlank(message = "Tên nhân viên / thiết bị giữ bàn không được để trống")
        @Size(max = 100, message = "Thông tin người giữ bàn tối đa 100 ký tự")
        String lockedBy
) {
}
