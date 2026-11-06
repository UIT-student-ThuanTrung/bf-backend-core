package com.bf.cashflow;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReceiptExpenseService {
    public record Expense(@Min(1) @Max(1) int schemaVersion,@NotNull UUID eventId,@NotNull UUID tenantId,
        @NotNull UUID branchId,@NotNull UUID receiptId,@NotNull @Pattern(regexp="CASH|BANK") String fund,
        @NotNull @DecimalMin(value="0",inclusive=false) @Digits(integer=14,fraction=0) BigDecimal amount) {}
    private final JdbcTemplate jdbc;
    public ReceiptExpenseService(JdbcTemplate jdbc){this.jdbc=jdbc;}
    @Transactional public void receive(Expense event){
        if(Boolean.TRUE.equals(jdbc.queryForObject("select rolsuper or rolbypassrls from pg_roles where rolname=current_user",Boolean.class)))throw new IllegalStateException("Cashflow runtime cannot bypass RLS");
        jdbc.queryForObject("select set_config('app.tenant_id',?,true)",String.class,event.tenantId().toString());
        jdbc.queryForObject("select set_config('app.branch_id',?,true)",String.class,event.branchId().toString());
        jdbc.queryForObject("select pg_advisory_xact_lock(hashtextextended(?,0))",Object.class,event.tenantId()+":"+event.receiptId());
        var prior=jdbc.query("select branch_id,fund,amount from cashbook_entries where tenant_id=? and source_type='RECEIPT_PAYMENT' and source_id=?",(r,n)->java.util.List.of(r.getObject(1,UUID.class),r.getString(2),r.getBigDecimal(3)),event.tenantId(),event.receiptId());
        if(!prior.isEmpty()) {
            var old=prior.getFirst();if(!old.get(0).equals(event.branchId())||!old.get(1).equals(event.fund())||((BigDecimal)old.get(2)).compareTo(event.amount())!=0)throw new org.springframework.web.server.ResponseStatusException(org.springframework.http.HttpStatus.CONFLICT,"Expense payload conflicts with original receipt");
            return;
        }
        jdbc.update("insert into cashbook_entries(tenant_id,branch_id,source_type,source_id,event_id,fund,amount) values (?,?,'RECEIPT_PAYMENT',?,?,?,?)",event.tenantId(),event.branchId(),event.receiptId(),event.eventId(),event.fund(),event.amount());
    }
}
