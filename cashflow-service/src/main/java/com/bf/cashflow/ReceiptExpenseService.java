package com.bf.cashflow;

import com.bf.common.exception.ConflictException;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.util.UUID;

@Service
public class ReceiptExpenseService {
    public record Expense(
            @Min(1) @Max(1) int schemaVersion,
            @NotNull UUID eventId,
            @NotNull UUID tenantId,
            @NotNull UUID branchId,
            @NotNull UUID receiptId,
            @NotNull @Pattern(regexp = "CASH|BANK") String fund,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 0)
                    BigDecimal amount) {}

    public record DrawerExpense(
            @Min(2) @Max(2) int schemaVersion,
            @NotNull UUID eventId,
            @NotNull UUID tenantId,
            @NotNull UUID branchId,
            @NotNull UUID receiptId,
            @NotNull @Pattern(regexp = "CASH") String fund,
            @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 14, fraction = 0)
                    BigDecimal amount,
            @NotNull UUID shiftId) {}

    @Transactional
    public void receiveDrawer(DrawerExpense event) {
        store.requireNonBypassRuntime();
        store.prepareScope(event.tenantId(), event.branchId());
        store.lockReceipt(event.tenantId(), event.receiptId());
        var prior = store.drawerReplay(event);
        if (prior.isPresent()) {
            if (!prior.get()) {
                throw new ConflictException("Expense conflicts with original drawer posting");
            }
            return;
        }
        if (!store.lockOpenDrawer(event)) {
            throw new ConflictException("Drawer unavailable in this branch");
        }
        store.insertDrawerExpense(event);
    }

    private final ReceiptExpenseStore store;

    public ReceiptExpenseService(ReceiptExpenseStore store) {
        this.store = store;
    }

    @Transactional
    public void receive(Expense event) {
        store.requireNonBypassRuntime();
        store.prepareScope(event.tenantId(), event.branchId());
        store.lockReceipt(event.tenantId(), event.receiptId());
        var prior = store.findPosting(event.tenantId(), event.receiptId());
        if (prior.isPresent()) {
            var old = prior.get();
            if (!old.branchId().equals(event.branchId())
                    || !old.fund().equals(event.fund())
                    || old.amount().compareTo(event.amount()) != 0) {
                throw new ConflictException("Expense payload conflicts with original receipt");
            }
            return;
        }
        store.insertExpense(
                event.tenantId(),
                event.branchId(),
                event.receiptId(),
                event.eventId(),
                event.fund(),
                event.amount());
    }
}
