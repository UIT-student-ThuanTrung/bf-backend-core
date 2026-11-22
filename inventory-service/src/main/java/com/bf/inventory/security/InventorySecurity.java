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
    /** Inventory has its own typed identity filter. Do not run the common
     * servlet filter afterwards and replace InventoryIdentity with a String. */
    @Bean
    org.springframework.boot.web.servlet.FilterRegistrationBean<com.bf.common.security.InternalAuthFilter> inventoryCommonIdentityRegistration(
            com.bf.common.security.InternalAuthFilter filter) {
        var registration=new org.springframework.boot.web.servlet.FilterRegistrationBean<>(filter);
        registration.setEnabled(false);
        return registration;
    }
    @Bean
    SecurityFilterChain inventoryChain(HttpSecurity http,
            @Value("${inventory.internal-secret}") String gatewaySecret,
            @Value("${inventory.recipe-secret}") String recipeSecret,
            @Value("${ORDER_INVENTORY_SECRET:}") String orderSecret) throws Exception {
        if (gatewaySecret.isBlank() || recipeSecret.isBlank() || gatewaySecret.equals(recipeSecret)) {
            throw new IllegalStateException("Distinct nonempty gateway and Recipe secrets are required");
        }
        if(!orderSecret.isBlank()&&(orderSecret.equals(gatewaySecret)||orderSecret.equals(recipeSecret)))
            throw new IllegalStateException("Order credential must be distinct from gateway and Recipe read credentials");
        http.csrf(csrf -> csrf.disable()) // Stateless internal-header authentication, no cookies.
            .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a -> a.requestMatchers("/v3/api-docs", "/v3/api-docs/**", "/error").permitAll().anyRequest().authenticated())
            .exceptionHandling(e -> e.authenticationEntryPoint((q,r,x) -> error(r,401))
                .accessDeniedHandler((q,r,x) -> error(r,403)))
            .addFilterBefore(new IdentityFilter(gatewaySecret,recipeSecret,orderSecret), UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    private static void error(HttpServletResponse response,int code) throws IOException {
        response.setStatus(code); response.setContentType("application/json");
        JsonMapper.builder().findAndAddModules().build().writeValue(response.getOutputStream(),ApiResponse.error(code,"Access denied"));
    }
    static class IdentityFilter extends OncePerRequestFilter {
        private final String gatewaySecret,recipeSecret,orderSecret;
        IdentityFilter(String gatewaySecret,String recipeSecret,String orderSecret) { this.gatewaySecret=gatewaySecret; this.recipeSecret=recipeSecret; this.orderSecret=orderSecret; }
        IdentityFilter(String gatewaySecret,String recipeSecret) { this(gatewaySecret,recipeSecret,""); }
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
                boolean internal=q.getRequestURI().equals("/internal/inventory/consumptions");
                boolean order=internal&&!orderSecret.isBlank()&&matches(secret,orderSecret);
                if(internal&&!order){error(r,401);return;}
                if (!order && !recipe && !matches(secret,gatewaySecret)) { error(r,401); return; }
                InventoryIdentity identity;
                try {
                    UUID tenant=UUID.fromString(q.getHeader("X-Tenant-Id"));
                    String branch=q.getHeader("X-Branch-Id");
                    identity=new InventoryIdentity(tenant,branch==null?null:UUID.fromString(branch),
                        recipe?null:UUID.fromString(q.getHeader("X-User-Id")),order?"ORDER":recipe?"RECIPE":q.getHeader("X-User-Role"));
                    if(order&&identity.branchId()==null){error(r,401);return;}
                } catch (IllegalArgumentException | NullPointerException ex) { error(r,401); return; }
                if (identity.role()==null) { error(r,403); return; }
                var auth=new UsernamePasswordAuthenticationToken(identity,null,List.of(new SimpleGrantedAuthority("ROLE_"+identity.role())));
                SecurityContextHolder.getContext().setAuthentication(auth);
                chain.doFilter(q,r);
            } finally { SecurityContextHolder.clearContext(); }
        }
    }
}
