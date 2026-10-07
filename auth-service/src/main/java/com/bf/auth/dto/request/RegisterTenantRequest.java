package com.bf.auth.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RegisterTenantRequest {

    @NotBlank(message = "Tenant name must not be blank")
    @Size(max = 255, message = "Tenant name must not exceed 255 characters")
    private String tenantName;

    @NotBlank(message = "Tenant code must not be blank")
    @Size(min = 3, max = 50, message = "Tenant code must be between 3 and 50 characters")
    @Pattern(
        regexp = "^[a-z0-9\\-]+$",
        message = "Tenant code must only contain lowercase letters, numbers, and hyphens (-)"
    )
    private String tenantCode;

    @NotBlank(message = "Full name must not be blank")
    @Size(max = 100, message = "Full name must not exceed 100 characters")
    private String fullName;

    @NotBlank(message = "Email must not be blank")
    @Email(message = "Invalid email address format")
    @Size(max = 100, message = "Email must not exceed 100 characters")
    private String email;

    @NotBlank(message = "Phone number must not be blank")
    @Pattern(
        regexp = "^(0|\\+84)[0-9]{9,10}$",
        message = "Invalid phone number format (e.g. 0901234567 or +84901234567)"
    )
    private String phone;

    @NotBlank(message = "Password must not be blank")
    @Size(min = 6, max = 50, message = "Password must be between 6 and 50 characters")
    private String password;
}
