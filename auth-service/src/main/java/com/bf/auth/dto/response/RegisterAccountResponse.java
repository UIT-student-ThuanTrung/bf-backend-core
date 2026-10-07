package com.bf.auth.dto.response;

import com.bf.auth.entity.enums.UserStatus;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.Instant;
import java.util.UUID;

@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class RegisterAccountResponse {

    private UUID userId;
    private String fullName;
    private String phone;
    private String email;
    private UserStatus status;
    private Instant createdAt;
    private String message;
}
