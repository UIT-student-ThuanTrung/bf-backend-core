package com.bf.inventory.security;

import com.bf.common.dto.ApiResponse;
import tools.jackson.databind.json.JsonMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration
public class InventorySecurity {
    @Bean
    SecurityFilterChain inventoryChain(HttpSecurity http,
            @Value("${inventory.internal-secret}") String gatewaySecret,
            @Value("${inventory.recipe-secret}") String recipeSecret) throws Exception {
        if (gatewaySecret.isBlank() || recipeSecret.isBlank() || gatewaySecret.equals(recipeSecret)) {
            throw new IllegalStateException("Distinct nonempty gateway and Recipe secrets are required");
        }
        http.csrf(csrf -> csrf.disable()) // Stateless internal-header authentication, no cookies.
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a.requestMatchers("/v3/api-docs", "/v3/api-docs/**").permitAll().anyRequest().authenticated())
            .exceptionHandling(e -> e.authenticationEntryPoint((q,r,x) -> error(r,401))
                .accessDeniedHandler((q,r,x) -> error(r,403)))
            .addFilterBefore(new IdentityFilter(gatewaySecret,recipeSecret), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    private static void error(HttpServletResponse response,int code) throws IOException {
        response.setStatus(code); response.setContentType("application/json");
        JsonMapper.builder().findAndAddModules().build().writeValue(response.getOutputStream(),ApiResponse.error(code,"Access denied"));
    }
    static class IdentityFilter extends OncePerRequestFilter {
        private final String gatewaySecret,recipeSecret;
        IdentityFilter(String gatewaySecret,String recipeSecret) { this.gatewaySecret=gatewaySecret; this.recipeSecret=recipeSecret; }
        @Override protected boolean shouldNotFilter(HttpServletRequest request) {
            return request.getMethod().equals("GET") && (request.getRequestURI().equals("/v3/api-docs") || request.getRequestURI().startsWith("/v3/api-docs/"));
        }
        private boolean matches(String supplied,String expected) {
            return supplied != null && MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),expected.getBytes(StandardCharsets.UTF_8));
        }
        @Override protected void doFilterInternal(HttpServletRequest q,HttpServletResponse r,FilterChain chain) throws ServletException,IOException {
            SecurityContextHolder.clearContext();
            try {
                String secret=q.getHeader("X-Internal-Secret");
                boolean recipe=matches(secret,recipeSecret);
                if (!recipe && !matches(secret,gatewaySecret)) { error(r,401); return; }
                InventoryIdentity identity;
                try {
                    UUID tenant=UUID.fromString(q.getHeader("X-Tenant-Id"));
                    String branch=q.getHeader("X-Branch-Id");
                    identity=new InventoryIdentity(tenant,branch==null?null:UUID.fromString(branch),
                        recipe?null:UUID.fromString(q.getHeader("X-User-Id")),recipe?"RECIPE":q.getHeader("X-User-Role"));
                } catch (IllegalArgumentException | NullPointerException ex) { error(r,401); return; }
                if (identity.role()==null) { error(r,403); return; }
                var auth=new UsernamePasswordAuthenticationToken(identity,null,List.of(new SimpleGrantedAuthority("ROLE_"+identity.role())));
                SecurityContextHolder.getContext().setAuthentication(auth);
                chain.doFilter(q,r);
            } finally { SecurityContextHolder.clearContext(); }
        }
    }
}
