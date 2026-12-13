package com.bf.cashflow.shift;

import com.bf.cashflow.cashbook.CashbookApi.Scope;

import io.swagger.v3.oas.annotations.media.Schema;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Objects;
import java.util.UUID;

@Service
public class CounterService {
    record Counter(
            UUID tenantId,
            UUID branchId,
            UUID deviceId,
            String label,
            String deviceType,
            String status) {}

    @Schema(name = "CounterOpening")
    public record Open(
            @NotNull UUID operationId,
            @NotNull @Pattern(regexp = "^(0|[1-9][0-9]{0,13})$") String amount,
            @Size(max = 1000) String note) {}

    @Schema(name = "CounterShiftState")
    public record View(
            @NotNull UUID deviceId,
            @NotNull String status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) boolean configured,
            String suggestedCash,
            UUID shiftId,
            String openingCash,
            String openingNote) {}

    private final Settlement settlement;
    private final CounterStore store;
    private final CounterClient client;
    private final TransactionTemplate tx;

    public CounterService(
            CounterStore store,
            CounterClient client,
            TransactionTemplate tx,
            Settlement settlement) {
        this.settlement = settlement;
        this.store = store;
        this.client = client;
        this.tx = tx;
    }

    @Schema(name = "OrderCounterChoice")
    public record Choice(@NotNull UUID shiftId, @NotNull String label) {}

    public List<Choice> choices(Scope scope) {
        var active =
                client.devices(scope.tenant(), scope.branch()).stream()
                        .filter(device -> "ACTIVE".equals(device.status()))
                        .map(Counter::deviceId)
                        .toList();
        return tx.execute(ignored -> store.choices(scope, active));
    }

    public View state(Scope scope, String authorization) {
        var pos = client.current(scope, authorization);
        return tx.execute(
                ignored -> {
                    var active = store.active(scope, pos);
                    if (active.isEmpty()) {
                        return new View(
                                pos.deviceId(),
                                "IDLE",
                                store.configured(scope),
                                store.previous(scope, pos)
                                        .map(value -> value.toPlainString())
                                        .orElse(null),
                                null,
                                null,
                                null);
                    }
                    var row = active.get();
                    if (!scope.actor().equals(row.actor())) {
                        return new View(pos.deviceId(), "OCCUPIED", true, null, null, null, null);
                    }
                    return view(pos, row);
                });
    }

    public View open(Scope scope, String authorization, Open request) {
        var pos = client.current(scope, authorization);
        var row = Objects.requireNonNull(tx.execute(ignored -> store.reserve(scope, pos, request)));
        if ("OPEN".equals(row.status())) {
            return view(pos, row);
        }
        if (!"OPENING".equals(row.status()) && !"PREPARED".equals(row.status())) {
            throw conflict("Ca này đã chốt hoặc đang chờ duyệt.");
        }
        // Each local phase commits before contacting Inventory. Replays repeat only the
        // unfinished transition with the same identity, including after an acknowledgement loss.
        if ("OPENING".equals(row.status())) {
            client.transition(scope, pos, row.id(), "PREPARING");
            tx.executeWithoutResult(
                    ignored -> store.advance(scope, pos, row.id(), "OPENING", "PREPARED"));
        }
        if (!pos.equals(client.current(scope, authorization))) {
            throw conflict("Quầy đã thay đổi.");
        }
        client.transition(scope, pos, row.id(), "OPEN");
        tx.executeWithoutResult(ignored -> store.advance(scope, pos, row.id(), "PREPARED", "OPEN"));
        return new View(
                pos.deviceId(),
                "OPEN",
                true,
                null,
                row.id(),
                row.amount().toPlainString(),
                row.note());
    }

    private static View view(Counter pos, CounterStore.Row row) {
        return new View(
                pos.deviceId(),
                row.status(),
                true,
                null,
                row.id(),
                row.amount().toPlainString(),
                row.note());
    }

    public Settlement.Preview preview(Scope scope, String authorization) {
        return settlement.preview(scope, client.current(scope, authorization));
    }

    public Settlement.Report close(Scope scope, String authorization, Settlement.Count count) {
        return settlement.close(scope, client.current(scope, authorization), count);
    }

    public List<Settlement.Report> reports(Scope scope, String authorization) {
        return settlement.reports(scope, client.current(scope, authorization));
    }

    static ResponseStatusException conflict(String reason) {
        return new ResponseStatusException(HttpStatus.CONFLICT, reason);
    }
}
