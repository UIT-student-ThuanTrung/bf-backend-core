package com.bf.auth.dto.request;

import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

public record RegisterAccountRequest(
    @NotBlank(message = "Full name must not be blank")
    @Size(max = 100, message = "Full name must not exceed 100 characters")
    String fullName,

    @NotBlank(message = "Phone number must not be blank")
    @Pattern(
        regexp = "^(0|\\+84)[0-9]{9,10}$",
        message = "Invalid phone number format (e.g. 0901234567 or +84901234567)"
    )
    String phone,

    @NotBlank(message = "Email must not be blank")
    @Email(message = "Invalid email address format")
    @Size(max = 100, message = "Email must not exceed 100 characters")
    String email
) {}
