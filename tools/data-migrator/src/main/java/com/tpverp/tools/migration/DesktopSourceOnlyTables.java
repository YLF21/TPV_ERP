package com.tpverp.tools.migration;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Per-copy authorization only; never a global exclusion or a destination mapping. */
final class DesktopSourceOnlyTables {
    static final Set<String> ALLOWED = Set.of("country", "documentono", "hanzipinyin", "informeespecial",
            "inventariodocstock", "tablapropiedad");

    static Set<String> read(JsonNode plan) {
        if (!plan.has("sourceOnlyTables")) return Set.of();
        JsonNode selected = plan.path("sourceOnlyTables");
        DesktopMigrationTransform.require(selected.isArray() && selected.size() <= ALLOWED.size(), "PLAN_SOURCE_ONLY_TABLES_INVALID");
        Set<String> result = new LinkedHashSet<>();
        for (JsonNode table : selected) {
            DesktopMigrationTransform.require(table.isTextual() && ALLOWED.contains(table.asText()), "PLAN_SOURCE_ONLY_TABLE_INVALID");
            DesktopMigrationTransform.require(result.add(table.asText()), "PLAN_SOURCE_ONLY_TABLE_DUPLICATE");
        }
        return Set.copyOf(result);
    }

    /** Strict, aggregate-only projection for durable receipts and read-only recovery. */
    static List<Map<String,Object>> audit(JsonNode rows) {
        if (rows.isMissingNode()) return List.of(); // Existing version-1 receipts.
        DesktopMigrationTransform.require(rows.isArray() && rows.size() <= ALLOWED.size(), "SOURCE_ONLY_AUDIT_INVALID");
        Set<String> seen = new LinkedHashSet<>();
        List<Map<String,Object>> result = new ArrayList<>();
        for (JsonNode row : rows) {
            String table = row.path("table").asText(); JsonNode count = row.path("rowCount");
            DesktopMigrationTransform.require(row.isObject() && ALLOWED.contains(table) && seen.add(table)
                    && "SOLO_ORIGEN".equals(row.path("status").asText()) && count.isIntegralNumber()
                    && count.canConvertToLong() && count.asLong() >= 0 && count.asLong() <= 9007199254740991L,
                    "SOURCE_ONLY_AUDIT_INVALID");
            result.add(Map.of("table", table, "rowCount", count.asLong(), "status", "SOLO_ORIGEN"));
        }
        return List.copyOf(result);
    }
}
