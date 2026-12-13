package com.bf.cashflow.shift;

import com.bf.cashflow.cashbook.CashbookApi.Scope;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class ShiftPolicyService {
    private final ShiftPolicyStore store;

    public ShiftPolicyService(ShiftPolicyStore store) {
        this.store = store;
    }

    @Schema(name = "ShiftPolicyChange")
    public record Change(
            @NotNull UUID operationId,
            @Schema(description = "Omit only for first configuration") UUID previousRevision,
            @NotNull Boolean blind,
            @NotNull @Pattern(regexp = "^(0|[1-9][0-9]*)$") String threshold) {}

    @Schema(name = "ShiftPolicyRevision")
    public record View(
            @NotNull UUID revision,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean blind,
            @NotNull String threshold) {}

    private static View view(ShiftPolicy p) {
        return new View(p.revision(), p.blind(), p.threshold().toPlainString());
    }

    @Transactional(readOnly = true)
    public List<View> current(Scope scope) {
        store.prepare(scope);
        return store.current(scope).map(r -> List.of(view(r.policy()))).orElseGet(List::of);
    }

    @Transactional
    public View configure(Scope scope, String role, Change change) {
        if (!ShiftPolicy.canConfigure(role)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN);
        }
        store.prepare(scope);
        store.lockBranch(scope);
        var policy =
                new ShiftPolicy(
                        change.operationId(), change.blind(), new BigDecimal(change.threshold()));
        var row = new ShiftPolicyStore.Row(policy, change.previousRevision(), scope.actor());
        var prior = store.find(scope, policy.revision());
        if (prior.isPresent()) {
            if (!prior.get().equals(row)) {
                throw conflict();
            }
            return view(policy);
        }
        var current = store.current(scope).map(r -> r.policy().revision()).orElse(null);
        if (!Objects.equals(current, change.previousRevision())) {
            throw conflict();
        }
        try {
            store.append(scope, row);
        } catch (DuplicateKeyException ex) {
            throw conflict();
        }
        return view(policy);
    }

    private static ResponseStatusException conflict() {
        return new ResponseStatusException(HttpStatus.CONFLICT, "Shift policy revision conflict");
    }
}
