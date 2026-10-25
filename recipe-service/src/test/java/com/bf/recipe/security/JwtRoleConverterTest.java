package com.bf.recipe.security;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.Collection;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DisplayName("Unit Test: JwtRoleConverter")
class JwtRoleConverterTest {

    private final JwtRoleConverter converter = new JwtRoleConverter();

    private Jwt createMockJwt(String roleClaim) {
        Map<String, Object> claims = (roleClaim != null)
                ? Map.of("role", roleClaim, "sub", "test-user-id")
                : Map.of("sub", "test-user-id");

        return new Jwt(
                "mock-token-value",
                Instant.now(),
                Instant.now().plusSeconds(3600),
                Map.of("alg", "RS256"),
                claims
        );
    }

    @Test
    @DisplayName("Chuyển đổi role 'OWNER' thành authority 'ROLE_OWNER'")
    void shouldConvertOwnerRole() {
        Jwt jwt = createMockJwt("OWNER");
        Collection<GrantedAuthority> authorities = converter.convert(jwt);

        assertThat(authorities)
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_OWNER");
    }

    @Test
    @DisplayName("Chuyển đổi role chữ thường 'cashier' thành authority 'ROLE_CASHIER'")
    void shouldConvertLowerCaseRole() {
        Jwt jwt = createMockJwt("cashier");
        Collection<GrantedAuthority> authorities = converter.convert(jwt);

        assertThat(authorities)
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_CASHIER");
    }

    @Test
    @DisplayName("Bảo toàn role khi đã có sẵn tiền tố 'ROLE_'")
    void shouldPreserveRolePrefixIfAlreadyPresent() {
        Jwt jwt = createMockJwt("ROLE_KITCHEN");
        Collection<GrantedAuthority> authorities = converter.convert(jwt);

        assertThat(authorities)
                .extracting(GrantedAuthority::getAuthority)
                .containsExactly("ROLE_KITCHEN");
    }

    @Test
    @DisplayName("Trả về danh sách rỗng khi claim 'role' là null")
    void shouldReturnEmptyWhenRoleClaimIsNull() {
        Jwt jwt = createMockJwt(null);
        Collection<GrantedAuthority> authorities = converter.convert(jwt);

        assertThat(authorities).isEmpty();
    }

    @Test
    @DisplayName("Trả về danh sách rỗng khi claim 'role' là khoảng trắng")
    void shouldReturnEmptyWhenRoleClaimIsBlank() {
        Jwt jwt = createMockJwt("   ");
        Collection<GrantedAuthority> authorities = converter.convert(jwt);

        assertThat(authorities).isEmpty();
    }
}
