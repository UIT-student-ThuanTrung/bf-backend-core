package com.bf.common.security;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Loads the registry shared by providers that grant access at tenant and branch scope.
 * Each provider selects its own operation and checks the expected caller.
 */
public final class BranchServiceCredentialRegistry {
    private static final ObjectMapper JSON = new ObjectMapper();

    private final String registryFile;

    private final String environment;

    private final String audience;

    public BranchServiceCredentialRegistry(String registryFile, String environment, String audience) {
        this.registryFile = registryFile;
        this.environment = environment;
        this.audience = audience;
    }

    public Optional<Credential> findActiveCredential(String bearer) throws IOException, NoSuchAlgorithmException {
        if (!bearer.matches("[A-Za-z0-9_-]{43}")) {
            return Optional.empty();
        }
        JsonNode bundle = loadRegistry();
        Instant now = Instant.now();
        byte[] fingerprint = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(bearer.getBytes(StandardCharsets.US_ASCII))).getBytes(StandardCharsets.US_ASCII);

        var identities = new HashSet<String>();
        var verifiers = new HashSet<String>();
        var active = new ArrayList<Grant>();
        Credential matched = null;
        for (JsonNode candidate : bundle.path("grants")) {
            Grant grant = parseGrant(candidate);
            if (!identities.add(grant.credential().id()) || !verifiers.add(grant.verifier())) {
                throw new IllegalArgumentException("Duplicate service credential");
            }
            if (candidate.path("enabled").asBoolean(false) && grant.isActiveAt(now)) {
                active.add(grant);
                if (MessageDigest.isEqual(fingerprint, grant.verifier().getBytes(StandardCharsets.US_ASCII))) {
                    matched = grant.credential();
                }
            }
        }
        validateRotation(active);
        return Optional.ofNullable(matched);
    }

    private JsonNode loadRegistry() throws IOException {
        if (registryFile.isBlank() || environment.isBlank()) {
            throw new IllegalArgumentException("Service credential registry is not configured");
        }
        Path path = Path.of(registryFile);
        if (Files.size(path) > 1_048_576) {
            throw new IllegalArgumentException("Service credential registry is too large");
        }
        JsonNode bundle = JSON.readTree(Files.readString(path));
        Instant expiry = Instant.parse(bundle.path("validUntil").asText());
        Instant now = Instant.now();
        if (bundle.path("schemaVersion").asInt() != 1 || !bundle.path("grants").isArray()
                || !now.isBefore(expiry) || expiry.isAfter(now.plus(Duration.ofMinutes(5)))) {
            throw new IllegalArgumentException("Invalid or expired service credential registry");
        }
        return bundle;
    }

    private Grant parseGrant(JsonNode candidate) {
        String id = candidate.path("credentialId").asText();
        String verifier = candidate.path("verifier").asText();
        String serviceId = candidate.path("serviceId").asText();
        Instant start = Instant.parse(candidate.path("notBefore").asText());
        Instant end = Instant.parse(candidate.path("expiresAt").asText());
        JsonNode actionsNode = candidate.path("actions");
        JsonNode scopesNode = candidate.path("allowedScopes");
        if (id.isBlank() || !verifier.matches("[a-f0-9]{64}") || serviceId.isBlank()
                || !end.isAfter(start) || Duration.between(start, end).compareTo(Duration.ofDays(30)) > 0
                || !audience.equals(candidate.path("audience").asText())
                || !environment.equals(candidate.path("environment").asText())
                || !actionsNode.isArray() || actionsNode.isEmpty() || !scopesNode.isArray() || scopesNode.isEmpty()
                || candidate.path("grantRevision").asText().isBlank()) {
            throw new IllegalArgumentException("Invalid service credential grant");
        }

        var actions = new HashSet<String>();
        for (JsonNode action : actionsNode) {
            if (!action.isTextual() || action.asText().isBlank()) {
                throw new IllegalArgumentException("Invalid service credential action");
            }
            actions.add(action.asText());
        }
        var scopes = new HashSet<Scope>();
        for (JsonNode scope : scopesNode) {
            scopes.add(new Scope(parseUuid(scope.path("tenantId").asText()), parseUuid(scope.path("branchId").asText())));
        }
        return new Grant(new Credential(id, serviceId, Set.copyOf(actions), Set.copyOf(scopes)), verifier, start, end);
    }

    private static void validateRotation(List<Grant> active) {
        for (int i = 0; i < active.size(); i++) {
            Grant first = active.get(i);
            for (int j = i + 1; j < active.size(); j++) {
                Grant second = active.get(j);
                if (first.credential().overlaps(second.credential())
                        && first.overlapDuration(second).compareTo(Duration.ofHours(24)) > 0) {
                    throw new IllegalArgumentException("Service credential rotation window exceeds 24 hours");
                }
            }
        }
    }

    private static UUID parseUuid(String value) {
        UUID parsed = UUID.fromString(value);
        if (!parsed.toString().equals(value)) {
            throw new IllegalArgumentException("Non-canonical service scope UUID");
        }
        return parsed;
    }

    public record Credential(String id, String serviceId, Set<String> actions, Set<Scope> scopes) {
        public boolean permits(UUID tenantId, UUID branchId) {
            return scopes.contains(new Scope(tenantId, branchId));
        }

        private boolean overlaps(Credential other) {
            return serviceId.equals(other.serviceId)
                    && !Collections.disjoint(actions, other.actions)
                    && !Collections.disjoint(scopes, other.scopes);
        }
    }

    public record Scope(UUID tenantId, UUID branchId) {}

    private record Grant(Credential credential, String verifier, Instant start, Instant end) {
        private boolean isActiveAt(Instant now) {
            return !now.isBefore(start) && now.isBefore(end);
        }

        private Duration overlapDuration(Grant other) {
            Instant overlapStart = start.isAfter(other.start) ? start : other.start;
            Instant overlapEnd = end.isBefore(other.end) ? end : other.end;
            return Duration.between(overlapStart, overlapEnd);
        }
    }
}
