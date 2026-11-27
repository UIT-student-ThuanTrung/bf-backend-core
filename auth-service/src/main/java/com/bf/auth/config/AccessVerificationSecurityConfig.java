package com.bf.auth.config;

import com.bf.auth.exception.RevocationOperationException;
import com.bf.auth.service.AccessVerificationService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.ArrayList;
import org.springframework.security.config.http.SessionCreationPolicy;
import java.util.Map;
import java.util.Set;

@Configuration(proxyBeanMethods=false)
public class AccessVerificationSecurityConfig {
    private final String registry;
    private final String environment;
    private final boolean localQa;
    private final ObjectMapper json=new ObjectMapper();
    public AccessVerificationSecurityConfig(@Value("${bf.service-trust.grants-file:}") String registry,
             @Value("${bf.service-trust.environment:}") String environment,
             @Value("${bf.service-trust.allow-loopback-http:false}") boolean localQa) {
        this.registry=registry;this.environment=environment;this.localQa=localQa;
    }
    @Bean @Order(-20)
    SecurityFilterChain accessVerificationChain(HttpSecurity http) throws Exception {
        http.securityMatcher("/internal/auth/v1/access-verify")
            .csrf(c->c.disable()).requestCache(c->c.disable()).sessionManagement(s->s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(a->a.anyRequest().authenticated())
            .addFilterBefore(new OncePerRequestFilter() {
                @Override protected void doFilterInternal(HttpServletRequest q,HttpServletResponse r,FilterChain chain) throws IOException,ServletException {
                    SecurityContextHolder.clearContext();
                    r.setHeader("Cache-Control","no-store");
                    try {
                        String caller=authenticate(q);
                        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(caller,null,List.of()));
                        chain.doFilter(q,r);
                    } catch(RevocationOperationException e) {
                        r.setStatus(e.status());r.setContentType("application/json");r.setHeader("Cache-Control","no-store");
                        json.writeValue(r.getOutputStream(),Map.of("status",e.status(),"message",e.getMessage()));
                    } finally { SecurityContextHolder.clearContext(); }
                }
            },UsernamePasswordAuthenticationFilter.class);
        return http.build();
    }
    private String authenticate(HttpServletRequest q) {
        try {
            boolean qa=localQa && "isolated-qa".equals(environment) && System.getenv("BF_QA_RUN_ID")!=null
                    && System.getenv("BF_QA_RUN_ID").matches("[a-f0-9]{32}") && InetAddress.getByName(q.getRemoteAddr()).isLoopbackAddress();
            if(!q.isSecure() && !qa) throw new RevocationOperationException(503);
            if(!"POST".equals(q.getMethod())) throw new RevocationOperationException(403);
            for(String h:List.of("X-User-Id","X-User-Role","X-Tenant-Id","X-Branch-Id","X-Internal-Secret","X-BF-Delegated-Token"))
                if(q.getHeader(h)!=null) throw new RevocationOperationException(401);
            var headers=q.getHeaders("Authorization");String header=headers.hasMoreElements()?headers.nextElement():"";
            if(headers.hasMoreElements() || !header.matches("Bearer [A-Za-z0-9_-]{43}")) throw new RevocationOperationException(401);
            if(registry.isBlank() || environment.isBlank() || Files.size(Path.of(registry))>1048576) throw new RevocationOperationException(503);
            JsonNode bundle=json.readTree(Files.readString(Path.of(registry)));Instant now=Instant.now();
            Instant validUntil=Instant.parse(bundle.path("validUntil").asText());
            if(bundle.path("schemaVersion").asInt()!=1 || !bundle.path("grants").isArray() || !now.isBefore(validUntil)
                || validUntil.isAfter(now.plusSeconds(300))) throw new RevocationOperationException(503);
            Set<String> ids=new HashSet<>(),verifiers=new HashSet<>();JsonNode selected=null;
            String fingerprint=AccessVerificationService.digest(header.substring(7));
            var active=new ArrayList<JsonNode>();
            for(JsonNode grant:bundle.path("grants")) {
                Instant start=Instant.parse(grant.path("notBefore").asText()),end=Instant.parse(grant.path("expiresAt").asText());
                if(!ids.add(grant.path("credentialId").asText()) || grant.path("credentialId").asText().isBlank()
                    || !verifiers.add(grant.path("verifier").asText()) || !grant.path("verifier").asText().matches("[a-f0-9]{64}")
                    || !end.isAfter(start) || Duration.between(start,end).compareTo(Duration.ofDays(30))>0
                    || !"auth-service".equals(grant.path("audience").asText()) || !environment.equals(grant.path("environment").asText())
                    || !Set.of("api-gateway","recipe-service","table-service").contains(grant.path("serviceId").asText())
                    || grant.path("actions").size()!=1 || !"ACCESS_VERIFY".equals(grant.path("actions").path(0).asText())
                    || grant.path("grantRevision").asText().isBlank()) throw new RevocationOperationException(503);
                if(grant.path("enabled").asBoolean(false) && !now.isBefore(start) && now.isBefore(end)) active.add(grant);
                if(MessageDigest.isEqual(fingerprint.getBytes(),grant.path("verifier").asText().getBytes())) selected=grant;
            }
            for(int i=0;i<active.size();i++)for(int j=i+1;j<active.size();j++) {
                var first=active.get(i);var second=active.get(j);
                if(!first.path("serviceId").asText().equals(second.path("serviceId").asText())) continue;
                Instant a=Instant.parse(first.path("notBefore").asText()),b=Instant.parse(second.path("notBefore").asText());
                Instant x=Instant.parse(first.path("expiresAt").asText()),y=Instant.parse(second.path("expiresAt").asText());
                if(Duration.between(a.isAfter(b)?a:b,x.isBefore(y)?x:y).compareTo(Duration.ofHours(24))>0) throw new RevocationOperationException(503);
            }
            if(selected==null || !selected.path("enabled").asBoolean(false) || now.isBefore(Instant.parse(selected.path("notBefore").asText()))
                || !now.isBefore(Instant.parse(selected.path("expiresAt").asText()))) throw new RevocationOperationException(401);
            return selected.path("serviceId").asText();
        } catch(RevocationOperationException e) { throw e; }
        catch(Exception e) { throw new RevocationOperationException(503); }
    }
}
