package com.bf.inventory.production;

import com.bf.inventory.api.InventoryException;
import com.bf.inventory.production.ExpiryModels.Entry;
import com.bf.inventory.production.ExpiryModels.Overview;
import com.bf.inventory.production.ExpiryModels.Proposal;
import com.bf.inventory.production.ExpiryModels.Request;
import com.bf.inventory.security.InventoryIdentity;
import org.springframework.jdbc.core.JdbcTemplate;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

final class ExpiryWorkflow {
    private static final String LOTS = """
            with lots as (
              select tenant_id,branch_id,ingredient_id,lot_id,lot_code,received_at,expires_at,remaining
              from purchase_lots where not voided
              union all
              select tenant_id,branch_id,ingredient_id,lot_id,upper(left(lot_id::text,8)),produced_at,
                     expires_at,remaining_quantity from production_lots where not blocked
            )
            """;
    private final JdbcTemplate db;
    private final InventoryIdentity w;

    ExpiryWorkflow(JdbcTemplate db, InventoryIdentity who) {
        this.db = db;
        this.w = who;
    }

    private List<Entry> lots(UUID id) {
        return db.query(LOTS + """
                select l.*,i.name,i.base_unit,i.kind,l.expires_at<=clock_timestamp() expired
                from lots l join ingredients i using(tenant_id,ingredient_id)
                where l.tenant_id=? and l.branch_id=? and l.remaining>0 and (?::uuid is null or lot_id=?)
                order by expires_at,received_at,lot_id
                """, (r, n) -> new Entry(r.getObject("lot_id", UUID.class), r.getObject("ingredient_id", UUID.class),
                r.getString("lot_code"),
                r.getString("name"), r.getString("base_unit"), r.getString("kind"),
                r.getTimestamp("received_at").toInstant(), r.getTimestamp("expires_at").toInstant(),
                r.getBigDecimal("remaining"), r.getBoolean("expired")), w.tenantId(), w.branchId(), id, id);
    }

    private List<Request> requests(UUID id) {
        return db.query(LOTS + """
                select e.*,l.lot_code,i.name,i.base_unit from expiry_requests e
                join lots l using(tenant_id,branch_id,lot_id)
                join ingredients i on i.tenant_id=e.tenant_id and i.ingredient_id=l.ingredient_id
                where e.tenant_id=? and e.branch_id=? and (?::uuid is null or request_id=?)
                order by (status='PENDING') desc,requested_at desc
                """, (r, n) -> new Request(r.getObject("request_id", UUID.class), r.getObject("lot_id", UUID.class),
                r.getString("lot_code"), r.getString("name"), r.getString("base_unit"), r.getBigDecimal("quantity"),
                r.getString("reason"), r.getString("status"), r.getTimestamp("requested_at").toInstant(),
                r.getTimestamp("decided_at") == null ? null : r.getTimestamp("decided_at").toInstant(),
                r.getObject("document_id", UUID.class)), w.tenantId(), w.branchId(), id, id);
    }

    Overview overview() {
        return new Overview(w.tenantId(), w.branchId(), lots(null), requests(null));
    }

    Entry verify(UUID id, BigDecimal amount) {
        var matches = lots(id);
        if (matches.size() != 1 || !matches.getFirst().expired()
                || amount.signum() <= 0 || matches.getFirst().remaining().compareTo(amount) < 0) {
            throw new InventoryException(409, "Chỉ hủy lượng còn tồn của lô đã hết hạn.");
        }
        return matches.getFirst();
    }

    Request propose(Proposal input) {
        var existing = requests(input.requestId());
        if (!existing.isEmpty()) {
            var old = existing.getFirst();
            if (!old.lotId().equals(input.lotId()) || old.quantity().compareTo(input.quantity()) != 0
                    || !old.reason().equals(input.reason().strip())) {
                throw new InventoryException(409, "Yêu cầu đã được dùng cho nội dung khác.");
            }
            return old;
        }
        verify(input.lotId(), input.quantity());
        if (db.update("""
                insert into expiry_requests(tenant_id,branch_id,request_id,lot_id,quantity,reason,requested_by)
                values(?,?,?,?,?,?,?) on conflict do nothing
                """, w.tenantId(), w.branchId(), input.requestId(), input.lotId(), input.quantity(),
                input.reason().strip(), w.userId()) != 1) {
            throw new InventoryException(409, "Lô này đã có đề nghị chờ duyệt.");
        }
        return requests(input.requestId()).getFirst();
    }

    Request request(UUID id) {
        return requests(id).stream().findFirst().orElseThrow(() -> new InventoryException(404, "Không tìm thấy đề nghị."));
    }

    Request finish(UUID id, String status, UUID document) {
        if (db.update("""
                update expiry_requests set status=?,document_id=?,decided_by=?,decided_at=clock_timestamp()
                where tenant_id=? and branch_id=? and request_id=? and status='PENDING' and requested_by<>?
                """, status, document, w.userId(), w.tenantId(), w.branchId(), id, w.userId()) != 1) {
            throw new InventoryException(409, "Không thể tự duyệt hoặc xử lý lại đề nghị.");
        }
        return request(id);
    }
}
