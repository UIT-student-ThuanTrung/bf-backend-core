package com.bf.recipe.security;

import org.springframework.core.convert.converter.Converter;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * Trích xuất claim 'role' từ JWT do auth-service phát hành
 * và chuyển đổi thành GrantedAuthority chuẩn của Spring Security (tiền tố 'ROLE_').
 * <p>
 * Ví dụ: claim role: "OWNER" -> authority: "ROLE_OWNER"
 */
@Component
public class JwtRoleConverter implements Converter<Jwt, Collection<GrantedAuthority>> {

    private static final String ROLE_CLAIM = "role";
    private static final String ROLE_PREFIX = "ROLE_";

    @Override
    public Collection<GrantedAuthority> convert(Jwt jwt) {
        String role = jwt.getClaimAsString(ROLE_CLAIM);
        if (role == null || role.isBlank()) {
            return Collections.emptyList();
        }

        String authorityName = role.trim().toUpperCase();
        if (!authorityName.startsWith(ROLE_PREFIX)) {
            authorityName = ROLE_PREFIX + authorityName;
        }

        return List.of(new SimpleGrantedAuthority(authorityName));
    }
}
