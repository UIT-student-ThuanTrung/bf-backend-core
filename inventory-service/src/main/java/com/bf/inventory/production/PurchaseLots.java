package com.bf.inventory.production;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.security.InventoryIdentity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

/** Called under the inventory transaction after locking the branch and ingredients. */
public final class PurchaseLots {
    private PurchaseLots() {}

    private record Bin(UUID id, BigDecimal remaining, boolean usable) {}

    public static void consume(JdbcTemplate db, InventoryIdentity w, UUID ingredient, UUID line,
                               BigDecimal amount, Instant at, BigDecimal balanceAfter) {
        var lots = db.query("""
                select lot_id,remaining,expires_at > greatest(?,clock_timestamp()) and received_at<=?
                from purchase_lots where tenant_id=? and branch_id=? and ingredient_id=? and not voided
                order by expires_at,received_at,lot_id for update
                """, (rs, n) -> new Bin(rs.getObject(1, UUID.class), rs.getBigDecimal(2), rs.getBoolean(3)),
                Timestamp.from(at), Timestamp.from(at), w.tenantId(), w.branchId(), ingredient);
        if (lots.isEmpty()) {
            return;
        }
        BigDecimal left = amount;
        BigDecimal tracked = BigDecimal.ZERO;
        for (var bin : lots) {
            BigDecimal take = bin.usable() ? left.min(bin.remaining()) : BigDecimal.ZERO;
            if (take.signum() > 0) {
                allocate(db, w, bin.id(), line, take);
                left = left.subtract(take);
            }
            tracked = tracked.add(bin.remaining().subtract(take));
        }
        if (balanceAfter.compareTo(tracked) < 0) {
            throw new InventoryException(409, "Không đủ hàng còn hạn để xuất kho.");
        }
    }

    static void allocate(JdbcTemplate db, InventoryIdentity w, UUID lot, UUID line, BigDecimal amount) {
        if (db.update("""
                update purchase_lots set remaining=remaining-? where tenant_id=? and branch_id=?
                and lot_id=? and not voided and remaining>=?
                """, amount, w.tenantId(), w.branchId(), lot, amount) != 1) {
            throw new InventoryException(409, "Số lượng còn lại của lô đã thay đổi.");
        }
        db.update("insert into purchase_allocations values(?,?,?,?,?)",
                w.tenantId(), w.branchId(), lot, line, amount);
    }

    public static void restore(JdbcTemplate db, InventoryIdentity w, UUID doc) {
        db.update("""
                update purchase_lots p set remaining=remaining+x.qty from (
                    select a.lot_id,sum(a.quantity) qty from purchase_allocations a
                    join inventory_processing_lines l using(tenant_id,branch_id,line_id)
                    where a.tenant_id=? and a.branch_id=? and l.document_id=? group by a.lot_id
                ) x where p.tenant_id=? and p.branch_id=? and p.lot_id=x.lot_id and not p.voided
                """, w.tenantId(), w.branchId(), doc, w.tenantId(), w.branchId());
    }

    public static void voidLot(JdbcTemplate db, InventoryIdentity w, UUID lot) {
        if (db.update("""
                update purchase_lots p set voided=true,remaining=0
                where tenant_id=? and branch_id=? and lot_id=? and not voided and remaining=received
                and not exists(select 1 from expiry_requests r where r.tenant_id=p.tenant_id
                    and r.branch_id=p.branch_id and r.lot_id=p.lot_id and r.status='PENDING')
                """, w.tenantId(), w.branchId(), lot) != 1) {
            throw new InventoryException(409, "Không thể thay phiếu khi lô đã sử dụng hoặc đang chờ duyệt hủy.");
        }
    }

    public static void checkBalance(JdbcTemplate db, InventoryIdentity w, UUID ingredient, BigDecimal balance) {
        var tracked = db.queryForObject("""
                select sum(remaining) from purchase_lots where tenant_id=? and branch_id=?
                and ingredient_id=? and not voided
                """, BigDecimal.class, w.tenantId(), w.branchId(), ingredient);
        if (tracked != null && balance.compareTo(tracked) < 0) {
            throw new InventoryException(409, "Tồn sau điều chỉnh thấp hơn tổng các lô. Hãy kiểm tra từng lô trước.");
        }
    }
}
