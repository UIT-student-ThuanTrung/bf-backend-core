package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record CreateBranchRequest(
        @NotBlank @Pattern(regexp = "[A-Za-z0-9][A-Za-z0-9_-]{0,29}") String branchCode,
        @NotBlank @Size(max = 120) String name,
        @Size(max = 255) String address,
        @Pattern(regexp = "(?:\\+?[0-9]{7,14})?") String phone) {
}
