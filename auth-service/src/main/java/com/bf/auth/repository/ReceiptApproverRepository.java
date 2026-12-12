package com.bf.auth.repository;

import com.bf.auth.dto.response.ReceiptApproverPage;
import com.bf.auth.dto.response.ReceiptApproverPage.ReceiptApprover;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.UUID;

@Repository
public class ReceiptApproverRepository {
    private static final String ELIGIBLE =
            """
            from users u
            left join receipt_approver_pins pin on pin.tenant_id=u.tenant_id and pin.user_id=u.id
            where u.tenant_id=? and u.status='ACTIVE' and u.role_code in ('OWNER','MANAGER')
              and coalesce(pin.pin_hash,u.password_hash) is not null
            """;
    private final JdbcTemplate jdbc;

    public ReceiptApproverRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public ReceiptApproverPage findEligible(UUID tenant, int page, int size) {
        long total = jdbc.queryForObject("select count(*) " + ELIGIBLE, Long.class, tenant);
        var choices =
                jdbc.query(
                        "select u.id,u.full_name,u.role_code "
                                + ELIGIBLE
                                + " order by lower(u.full_name),u.id limit ? offset ?",
                        (row, number) ->
                                new ReceiptApprover(
                                        row.getObject("id", UUID.class),
                                        row.getString("full_name"),
                                        row.getString("role_code")),
                        tenant,
                        size,
                        (long) page * size);
        return new ReceiptApproverPage(
                choices, page, size, total, (int) ((total + size - 1) / size));
    }
}
