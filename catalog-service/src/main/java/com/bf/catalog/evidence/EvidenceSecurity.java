package com.bf.catalog.evidence;

import com.bf.common.dto.ApiResponse;
import com.bf.common.security.InternalAuthFilter;
import jakarta.servlet.*;
import jakarta.servlet.http.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

@Configuration(proxyBeanMethods=false)
public class EvidenceSecurity {
    public static final String ROOT="/internal/catalog/v1/recipe-owner-evidence";
    public record Principal(UUID principalId,EvidenceSettings.Scope scope,String credentialId,String grantRevision) {}
    @Bean FilterRegistrationBean<InternalAuthFilter> catalogCommonIdentityRegistration(InternalAuthFilter filter){
        var registration=new FilterRegistrationBean<>(filter);registration.setEnabled(false);return registration;
    }
    @Bean @Order(0) SecurityFilterChain evidenceChain(HttpSecurity http,EvidenceSettings settings,
            @Value("${security.internal.secret-key}") String gatewaySecret)throws Exception{
        var grants=settings.grants()==null?List.<EvidenceSettings.Grant>of():List.copyOf(settings.grants());
        var secrets=new HashSet<String>();var ids=new HashSet<String>();
        for(var g:grants){
            if(g.secret()==null||g.secret().isBlank()||g.secret().equals(gatewaySecret)||!secrets.add(g.secret())||g.credentialId()==null||!ids.add(g.credentialId())
               ||g.principalId()==null||g.allowedScopes()==null||g.allowedScopes().isEmpty()||g.allowedScopes().stream().anyMatch(s->s.tenantId()==null||s.branchId()==null)
               ||g.revision()==null||!g.revision().matches("[1-9][0-9]{0,18}")||g.actions()==null||g.actions().isEmpty()
               ||!Set.of("RECIPE_CATALOG_CAPTURE","RECIPE_CATALOG_CLAIM","RECIPE_CATALOG_READ","RECONCILE_READ").containsAll(g.actions()))
                throw new IllegalStateException("Invalid Catalog evidence service grant configuration");
        }
        http.securityMatcher(ROOT, ROOT + "/**").csrf(c->c.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a.anyRequest().authenticated())
            .addFilterBefore(new OncePerRequestFilter(){
                @Override protected void doFilterInternal(HttpServletRequest q,HttpServletResponse r,FilterChain chain)throws ServletException,IOException{
                    SecurityContextHolder.clearContext();
                    try{
                        String supplied=q.getHeader("X-Internal-Secret");EvidenceSettings.Grant grant=null;
                        for(var g:grants)if(g.enabled()&&supplied!=null&&MessageDigest.isEqual(supplied.getBytes(StandardCharsets.UTF_8),g.secret().getBytes(StandardCharsets.UTF_8)))grant=g;
                        if(grant==null)throw new EvidenceFailure(401,"SERVICE_AUTH_REQUIRED");
                        var scope=new EvidenceSettings.Scope(EvidenceJson.uuid(q.getHeader("X-Tenant-Id")),EvidenceJson.uuid(q.getHeader("X-Branch-Id")));
                        if(!grant.allowedScopes().contains(scope))throw new EvidenceFailure(403,"SERVICE_SCOPE_FORBIDDEN");
                        String action=q.getMethod().equals("GET")?"RECIPE_CATALOG_READ":q.getMethod().equals("POST")&&q.getRequestURI().equals(ROOT)?"RECIPE_CATALOG_CAPTURE":"RECIPE_CATALOG_CLAIM";
                        if(!grant.actions().contains(action)&&!(q.getMethod().equals("GET")&&grant.actions().contains("RECONCILE_READ")))throw new EvidenceFailure(403,"PURPOSE_FORBIDDEN");
                        var principal=new Principal(grant.principalId(),scope,grant.credentialId(),grant.revision());
                        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(principal,null,List.of(new SimpleGrantedAuthority(action))));
                        chain.doFilter(q,r);
                    }catch(EvidenceFailure e){writeError(r,e);}finally{SecurityContextHolder.clearContext();}
                }
            },UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    @Bean @Order(1) SecurityFilterChain catalogLegacyChain(HttpSecurity http,InternalAuthFilter filter)throws Exception{
        http.csrf(c->c.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a.requestMatchers("/v3/api-docs/**","/swagger-ui/**","/swagger-ui.html","/actuator/**","/ws/**","/internal/**","/error").permitAll().anyRequest().authenticated())
            .exceptionHandling(e->e.authenticationEntryPoint((q,r,x)->writeLegacyError(r,401,"Unauthorized: Authentication token is missing, invalid or expired"))
                .accessDeniedHandler((q,r,x)->writeLegacyError(r,403,"Access denied: You do not have permission to perform this action")))
            .addFilterBefore(filter,UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    static void writeError(HttpServletResponse r,EvidenceFailure e)throws IOException{
        r.setStatus(e.status);r.setContentType("application/json");
        new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValue(r.getOutputStream(),ApiResponse.error(e.status,"Catalog evidence request rejected",Map.of("errorCode",e.code)));
    }
    private static void writeLegacyError(HttpServletResponse r,int code,String message)throws IOException{
        r.setStatus(code);r.setContentType("application/json");new com.fasterxml.jackson.databind.ObjectMapper().findAndRegisterModules().writeValue(r.getOutputStream(),ApiResponse.error(code,message));
    }
}
