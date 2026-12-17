package com.bf.catalog.evidence;

import com.fasterxml.jackson.databind.node.ObjectNode;

import org.springframework.jdbc.core.JdbcTemplate;

import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

/** Must execute inside the capture REPEATABLE READ transaction. No live entity serialization. */
public class EvidenceGraphReader {
    private final JdbcTemplate jdbc;

    public EvidenceGraphReader(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    protected void afterVariantRead() {}

    ObjectNode read(UUID tenant, UUID variant, Set<UUID> selected) {
        var rows =
                jdbc.queryForList(
                        "select v.tenant_id vt,v.product_id,v.is_active,p.tenant_id pt,p.status"
                            + " from product_variants v join products p on p.id=v.product_id where"
                            + " v.id=? and v.tenant_id=?",
                        variant,
                        tenant);
        if (rows.size() != 1) {
            throw new EvidenceFailure(422, "OWNER_NOT_ELIGIBLE");
        }
        var row = rows.getFirst();
        requireTenant(row.get("vt"), tenant);
        requireTenant(row.get("pt"), tenant);
        if (!Boolean.TRUE.equals(row.get("is_active")) || !"ACTIVE".equals(row.get("status"))) {
            throw new EvidenceFailure(422, "OWNER_NOT_ELIGIBLE");
        }
        afterVariantRead();
        if (!Boolean.TRUE.equals(
                jdbc.queryForObject(
                        "select catalog_owner_graph_valid(?)", Boolean.class, variant))) {
            throw new EvidenceFailure(422, "OWNER_GRAPH_INCOMPLETE");
        }
        var graph = EvidenceJson.object();
        graph.put("productId", row.get("product_id").toString());
        graph.put("productStatus", row.get("status").toString());
        graph.put("variantId", variant.toString());
        graph.put("variantActive", true);
        var groups = graph.putArray("groups");
        var found = new HashSet<UUID>();
        var links =
                jdbc.queryForList(
                        "select l.tenant_id lt,g.* from product_option_groups l join option_groups"
                            + " g on g.id=l.option_group_id where l.product_id=? and l.tenant_id=?"
                            + " order by g.id::text limit 4097",
                        row.get("product_id"),
                        tenant);
        if (links.size() > 4096) {
            throw new EvidenceFailure(422, "RESOURCE_LIMIT");
        }
        int nodes = 6;
        for (var g : links) {
            if ((nodes += 8) > 4096) {
                throw new EvidenceFailure(422, "RESOURCE_LIMIT");
            }
            requireTenant(g.get("lt"), tenant);
            requireTenant(g.get("tenant_id"), tenant);
            var n = groups.addObject();
            n.put("optionGroupId", g.get("id").toString());
            boolean active = (Boolean) g.get("is_active");
            n.put("active", active);
            String type = (String) g.get("selection_type");
            int min = ((Number) g.get("min_select")).intValue(),
                    max = ((Number) g.get("max_select")).intValue();
            boolean required = (Boolean) g.get("is_required");
            if (!Set.of("SINGLE", "MULTI").contains(type)
                    || min < 0
                    || max < min
                    || (type.equals("SINGLE") && max > 1)) {
                throw new EvidenceFailure(422, "OWNER_GRAPH_INCOMPLETE");
            }
            n.put("selectionType", type);
            n.put("required", required);
            n.put("minSelect", min);
            n.put("maxSelect", max);
            var items = n.putArray("options");
            int count = 0;
            var options =
                    jdbc.queryForList(
                            "select * from option_items where option_group_id=? and tenant_id=?"
                                    + " order by id::text limit 4097",
                            g.get("id"),
                            tenant);
            if (options.size() > 4096) {
                throw new EvidenceFailure(422, "RESOURCE_LIMIT");
            }
            for (var item : options) {
                if ((nodes += 5) > 4096) {
                    throw new EvidenceFailure(422, "RESOURCE_LIMIT");
                }
                requireTenant(item.get("tenant_id"), tenant);
                UUID id = (UUID) item.get("id");
                boolean itemActive = (Boolean) item.get("is_active");
                items.addObject()
                        .put("optionItemId", id.toString())
                        .put("active", itemActive)
                        .put("topping", (Boolean) item.get("is_topping"))
                        .put("isDefault", (Boolean) item.get("is_default"));
                if (selected.contains(id)) {
                    if (!active || !itemActive) {
                        throw new EvidenceFailure(422, "OPTION_SELECTION_INVALID");
                    }
                    count++;
                    found.add(id);
                }
            }
            if (active && (count < Math.max(min, required ? 1 : 0) || count > max)) {
                throw new EvidenceFailure(422, "OPTION_SELECTION_INVALID");
            }
        }
        if (!found.equals(selected)) {
            throw new EvidenceFailure(422, "OPTION_SELECTION_INVALID");
        }
        EvidenceJson.canonical(graph);
        return graph;
    }

    private void requireTenant(Object actual, UUID expected) {
        if (!expected.equals(actual)) {
            throw new EvidenceFailure(422, "OWNER_GRAPH_INCOMPLETE");
        }
    }
}
