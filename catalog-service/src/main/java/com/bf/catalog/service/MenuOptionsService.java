package com.bf.catalog.service;

import com.bf.common.exception.BadRequestException;
import com.bf.common.exception.ResourceNotFoundException;
import com.bf.common.multitenancy.TenantContextHolder;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Objects;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class MenuOptionsService {
    private final JdbcTemplate db;

    public record Item(UUID id, String name, Long price, Boolean topping) {}

    public record Definition(String name, Integer minimum, Integer maximum, List<Item> items) {}

    public record Group(UUID id, String name, int minimum, int maximum, List<Item> items, List<UUID> products) {}

    public record Assignment(List<UUID> previous, List<UUID> groups) {}

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public List<Group> list() {
        UUID tenant = TenantContextHolder.requireTenantId();
        var groups = db.query("""
                SELECT id, group_name, min_select, max_select FROM option_groups
                WHERE tenant_id=? AND is_active ORDER BY sort_order, group_name, id
                """, (rs, n) -> new Group(rs.getObject(1, UUID.class), rs.getString(2),
                rs.getInt(3), rs.getInt(4), new ArrayList<>(), new ArrayList<>()), tenant);
        var index = new HashMap<UUID, Group>();
        groups.forEach(g -> index.put(g.id(), g));
        db.query("""
                SELECT option_group_id, id, item_name, price_delta, is_topping FROM option_items
                WHERE tenant_id=? AND is_active ORDER BY sort_order, item_name, id
                """, rs -> {
                var group = index.get(rs.getObject(1, UUID.class));
                if (group != null) {
                    group.items().add(new Item(rs.getObject(2, UUID.class), rs.getString(3),
                            rs.getLong(4), rs.getBoolean(5)));
                }
            }, tenant);
        db.query("SELECT option_group_id, product_id FROM product_option_groups WHERE tenant_id=?", rs -> {
            var group = index.get(rs.getObject(1, UUID.class));
            if (group != null) {
                group.products().add(rs.getObject(2, UUID.class));
            }
        }, tenant);
        return groups;
    }

    static void validate(Definition input) {
        if (input == null || invalidName(input.name()) || input.items() == null
                || input.minimum() == null || input.maximum() == null || input.minimum() < 0
                || input.maximum() < 1 || input.minimum() > input.maximum()
                || input.maximum() > input.items().size()) {
            throw new BadRequestException("Kiểm tra tên nhóm và giới hạn chọn.");
        }
        Set<String> names = new HashSet<>();
        Set<UUID> keys = new HashSet<>();
        for (Item row : input.items()) {
            if (row == null || invalidName(row.name()) || row.price() == null || row.price() < 0
                    || row.price() > 99999999999999L || row.topping() == null
                    || !names.add(row.name().strip().toLowerCase(Locale.ROOT))
                    || (row.id() != null && !keys.add(row.id()))) {
                throw new BadRequestException("Kiểm tra tên, giá và lựa chọn trùng.");
            }
        }
    }

    private static boolean invalidName(String value) {
        return value == null || value.isBlank() || value.length() > 80;
    }

    private static String code(UUID id) {
        return id.toString().replace("-", "").substring(0, 30);
    }

    @Transactional
    public UUID save(UUID existing, Definition input) {
        UUID tenant = TenantContextHolder.requireTenantId();
        validate(input);
        UUID group = existing == null ? UUID.randomUUID() : existing;
        String type = input.maximum() == 1 ? "SINGLE" : "MULTI";
        if (existing == null) {
            db.update("""
                    INSERT INTO option_groups
                    (id,tenant_id,group_code,group_name,selection_type,min_select,max_select,is_required)
                    VALUES (?,?,?,?,?,?,?,?)
                    """, group, tenant, code(group), input.name().strip(), type, input.minimum(),
                    input.maximum(), input.minimum() > 0);
        } else if (db.update("""
                UPDATE option_groups SET group_name=?, selection_type=?, min_select=?, max_select=?,
                is_required=?, updated_at=CURRENT_TIMESTAMP WHERE tenant_id=? AND id=? AND is_active
                """, input.name().strip(), type, input.minimum(), input.maximum(),
                input.minimum() > 0, tenant, group) != 1) {
            throw new ResourceNotFoundException("Không tìm thấy nhóm.");
        }
        var remaining = new HashSet<>(db.queryForList("""
                SELECT id FROM option_items WHERE tenant_id=? AND option_group_id=? AND is_active
                """, UUID.class, tenant, group));
        int order = 0;
        for (Item item : input.items()) {
            if (item.id() == null) {
                UUID id = UUID.randomUUID();
                db.update("""
                        INSERT INTO option_items
                        (id,tenant_id,option_group_id,item_code,item_name,price_delta,is_topping,sort_order)
                        VALUES (?,?,?,?,?,?,?,?)
                        """, id, tenant, group, code(id), item.name().strip(), item.price(), item.topping(), order);
            } else if (!remaining.remove(item.id()) || db.update("""
                    UPDATE option_items SET item_name=?, price_delta=?, sort_order=?, updated_at=CURRENT_TIMESTAMP
                    WHERE tenant_id=? AND option_group_id=? AND id=? AND is_active AND is_topping=?
                    """, item.name().strip(), item.price(), order, tenant, group, item.id(), item.topping()) != 1) {
                throw new BadRequestException("Lựa chọn không thuộc nhóm hoặc đã thay đổi.");
            }
            order++;
        }
        for (UUID removedId : remaining) {
            db.update("""
                    UPDATE option_items SET is_active=false, updated_at=CURRENT_TIMESTAMP
                    WHERE tenant_id=? AND option_group_id=? AND id=? AND is_active
                    """, tenant, group, removedId);
        }
        return group;
    }

    @Transactional
    public void deactivateGroup(UUID groupId) {
        UUID tenant = TenantContextHolder.requireTenantId();
        int updated = db.update("""
                UPDATE option_groups SET is_active=false, updated_at=CURRENT_TIMESTAMP
                WHERE tenant_id=? AND id=? AND is_active
                """, tenant, groupId);
        if (updated != 1) {
            throw new ResourceNotFoundException("Không tìm thấy nhóm.");
        }
        db.update("""
                UPDATE option_items SET is_active=false, updated_at=CURRENT_TIMESTAMP
                WHERE tenant_id=? AND option_group_id=? AND is_active
                """, tenant, groupId);
    }

    @Transactional
    public UUID assign(UUID product, Assignment input) {
        UUID tenant = TenantContextHolder.requireTenantId();
        if (input == null || invalidIds(input.groups()) || invalidIds(input.previous())) {
            throw new BadRequestException("Danh sách nhóm không hợp lệ.");
        }
        if (db.queryForList("SELECT id FROM products WHERE tenant_id=? AND id=? FOR UPDATE",
                UUID.class, tenant, product).isEmpty()) {
            throw new ResourceNotFoundException("Không tìm thấy món.");
        }
        var current = db.queryForList("""
                SELECT l.option_group_id FROM product_option_groups l
                JOIN option_groups g ON g.id=l.option_group_id AND g.tenant_id=l.tenant_id
                WHERE l.tenant_id=? AND l.product_id=? AND g.is_active
                """, UUID.class, tenant, product);
        if (!new HashSet<>(current).equals(new HashSet<>(input.previous()))) {
            throw new BadRequestException("Danh sách nhóm đã thay đổi. Hãy tải lại.");
        }
        for (UUID id : current) {
            if (!input.groups().contains(id)) {
                db.update("DELETE FROM product_option_groups WHERE tenant_id=? AND product_id=? AND option_group_id=?",
                        tenant, product, id);
            }
        }
        for (UUID id : input.groups()) {
            if (!current.contains(id) && db.update("""
                    INSERT INTO product_option_groups (tenant_id,product_id,option_group_id)
                    SELECT tenant_id,?,id FROM option_groups WHERE tenant_id=? AND id=? AND is_active
                    """, product, tenant, id) != 1) {
                throw new BadRequestException("Nhóm không khả dụng.");
            }
        }
        return product;
    }

    private static boolean invalidIds(List<UUID> ids) {
        return ids == null || ids.stream().anyMatch(Objects::isNull)
                || new HashSet<>(ids).size() != ids.size();
    }
}
