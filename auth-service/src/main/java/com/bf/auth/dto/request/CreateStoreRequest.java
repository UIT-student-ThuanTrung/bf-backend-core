package com.bf.auth.dto.request;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class CreateStoreRequest {

    @NotNull(message = "User ID must not be null")
    private UUID userId;

    @NotBlank(message = "Store name must not be blank")
    @Size(max = 255, message = "Store name must not exceed 255 characters")
    private String storeName;

    @NotBlank(message = "Tenant code must not be blank")
    @Size(min = 3, max = 50, message = "Tenant code must be between 3 and 50 characters")
    @Pattern(
        regexp = "^[a-z0-9\\-]+$",
        message = "Tenant code must only contain lowercase letters, numbers, and hyphens (-)"
    )
    private String tenantCode;

    @NotBlank(message = "Password must not be blank")
    @Size(min = 6, max = 50, message = "Password must be between 6 and 50 characters")
    private String password;
}
