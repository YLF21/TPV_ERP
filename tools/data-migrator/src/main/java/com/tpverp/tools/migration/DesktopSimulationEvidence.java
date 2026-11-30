package com.tpverp.tools.migration;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Bounded, deterministic navigation evidence. Never includes source values in issue locations. */
final class DesktopSimulationEvidence {
    private static final int LIMIT = 100;
    private final Map<String, LinkedHashSet<Map<String, Object>>> locations = new LinkedHashMap<>();
    private final Set<String> truncated = new LinkedHashSet<>();
    private final Map<String, Impact> impacts = new LinkedHashMap<>();
    private final Map<String, Boolean> blocking = new LinkedHashMap<>();

    DesktopSimulationEvidence(JsonNode plan) {
        for (JsonNode rule : plan.path("rules")) impacts.put(rule.path("id").asText(), new Impact(rule));
    }

    void add(String code, String sourceRowId, String field) {
        String table = sourceRowId.substring(0, sourceRowId.indexOf(':'));
        addLocation(code, Map.of("table", table, "sourceRowId", sourceRowId, "field", field == null ? "" : field, "filters", Map.of()));
    }

    private void addLocation(String code, Map<String, Object> location) {
        var items = locations.computeIfAbsent(code, ignored -> new LinkedHashSet<>());
        if (items.contains(location)) return;
        if (items.size() < LIMIT) items.add(location); else truncated.add(code);
    }

    void observe(DesktopMigrationTransform.Preview row) {
        row.issues().forEach(issue -> blocking.merge(issue.code(), "BLOCKING".equals(issue.severity()), (left, right) -> left || right));
        String table = row.sourceRowId().substring(0, row.sourceRowId().indexOf(':'));
        for (Impact impact : impacts.values()) {
            JsonNode rule = impact.rule;
            if (!table.equals(rule.path("table").asText()) || !DesktopMigrationTransform.selected(row.sourceRowId(), row.source(), rule.path("selection"))) continue;
            impact.matched++;
            var changes = row.changes().stream().filter(change -> change.rule().equals(rule.path("id").asText())
                    && !java.util.Objects.equals(change.before(), change.after())).toList();
            if (!changes.isEmpty()) impact.changed++;
            // Only numeric economic/quantity examples: identifiers, contact details and free text stay local to ROWS.
            if (impact.example == null) for (var change : changes) {
                if (!Set.of("PrecioDetalle", "PrecioMayor", "PrecioSocio", "PrecioCoste", "PrecioOferta", "MiniStock", "MaxiStock", "CantidadPorUnidad", "stock", "Descuento",
                        "targetRetailPrice", "targetWholesalePrice", "targetMemberPrice", "targetCostPrice", "targetOfferPrice", "targetLoyaltyBalance").contains(change.field())) continue;
                if (!numeric(change.before()) || !numeric(change.after())) continue;
                impact.example = Map.of("field", change.field(), "before", change.before(), "after", change.after());
                break;
            }
        }
    }

    void warning(String code) { blocking.putIfAbsent(code, false); }

    List<Map<String, Object>> ruleImpacts() {
        List<Map<String, Object>> result = new ArrayList<>();
        impacts.forEach((id, impact) -> {
            Map<String, Object> item = new LinkedHashMap<>(Map.of("ruleId", id, "matchedRows", impact.matched, "changedRows", impact.changed));
            if (impact.example != null) item.put("example", impact.example);
            result.add(item);
        });
        return List.copyOf(result);
    }

    Map<String, Object> issue(String code, long count, Set<String> availableTables) {
        if (!locations.containsKey(code)) {
            for (String table : relatedTables(code, availableTables))
                addLocation(code, Map.of("table", table, "sourceRowId", "", "field", "", "filters", Map.of()));
        }
        var found = List.copyOf(locations.getOrDefault(code, new LinkedHashSet<>()));
        Map<String, Object> result = new LinkedHashMap<>(Map.of("code", code, "count", count, "locations", found, "locationsTruncated", truncated.contains(code),
                "locationPrecision", found.isEmpty() ? "SOURCE" : found.stream().anyMatch(item -> !item.get("sourceRowId").equals("")) ? "ROW" : "TABLE"));
        result.put("severity", blocking.getOrDefault(code, true) ? "BLOCKING" : "WARNING");
        if (code.equals(DesktopAddressFieldOmission.WARNING)) {
            result.put("countUnit", "FIELDS");
            result.put("explanation", "EXPLICIT_OVERSIZED_ADDRESS_COMPONENT_WRITTEN_AS_NULL");
            result.put("resolutionAction", "KEEP_PARTY_ADDRESS_AND_OTHER_COMPONENTS_NO_DEFAULT_OR_TRUNCATION");
        }
        if (code.equals(DesktopProductBarcodeProjection.CODE)) {
            result.put("countUnit", "GROUPS");
            result.put("explanation", "SHARED_SECONDARY_BARCODE_REMOVED_FROM_ALL_AFFECTED_PRODUCTS");
            result.put("resolutionAction", "AUTOMATIC_KEEP_PRODUCTS_PRIMARY_CODES_AND_UNIQUE_BARCODES");
        }
        if (code.equals("DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION")) {
            result.put("explanation", "DAILY_TOTAL_NOT_PROVEN_OUTSTANDING_AT_SAME_CUTOFF");
            result.put("requiredEvidence", List.of("DAILY_TOTAL_MEANING", "BALANCE_CUTOFF", "PAYMENT_STATE_AT_CUTOFF", "PARTY_IDENTITY"));
            result.put("resolutionAction", "REVIEW_SOURCE_STATEMENT_NOT_A_TRANSFORMATION_RULE");
        }
        if (code.equals("STOCK_SNAPSHOT_REQUIRES_VERIFICATION")) {
            result.put("explanation", "NONEMPTY_MOVEMENT_HISTORY_WITHOUT_CURRENT_STOCK_SNAPSHOT");
            result.put("resolutionAction", "VERIFY_AUTHORITATIVE_STOCK_SNAPSHOT_NO_MOVEMENT_REPLAY");
        }
        return result;
    }

    private static List<String> relatedTables(String code, Set<String> available) {
        Set<String> candidates = new LinkedHashSet<>();
        if (code.startsWith("SOURCE_TABLE_UNREVIEWED_")) candidates.add(code.substring("SOURCE_TABLE_UNREVIEWED_".length()).toLowerCase(java.util.Locale.ROOT));
        else if (code.startsWith("UNMAPPED_TABLE_")) candidates.add(code.substring("UNMAPPED_TABLE_".length()).toLowerCase(java.util.Locale.ROOT));
        else if (code.startsWith("SOLO_ORIGEN_")) candidates.add(code.substring("SOLO_ORIGEN_".length()).toLowerCase(java.util.Locale.ROOT));
        else if (code.startsWith("DEBT_DAILY_")) candidates.addAll(List.of("clientediariototal", "proveedordiariototal", "ticketsincobrado", "otrosincobrado", "otrosinpagado"));
        else if (code.startsWith("DEBT_")) candidates.addAll(List.of("ticketsincobrado", "otrosincobrado", "otrosinpagado"));
        else if (code.startsWith("HISTORY_")) {
            if (code.contains("INVOICE")) candidates.addAll(List.of("factura", "facturaarticulo", "facturaivatotal"));
            else if (code.contains("SUPPLIER_DELIVERY")) candidates.addAll(List.of("albaranproveedor", "albaranproveedorarticulo"));
            else if (code.contains("SALES_DELIVERY")) candidates.addAll(List.of("albaran", "albaranarticulo"));
            else if (code.contains("EXTRA")) candidates.addAll(List.of("extra", "extraarticulo", "extraivatotal"));
            else candidates.addAll(List.of("ticket", "ticketarticulo", "ticketivatotal", "factura", "extra", "albaran", "albaranproveedor"));
        } else if (code.startsWith("STOCK_")) candidates.add("stock");
        else if (code.startsWith("VOUCHER_") || code.startsWith("SHARED_VOUCHER_") || code.startsWith("RESOLUTION_VOUCHER_")) candidates.add("vale");
        else if (code.startsWith("TAX_")) candidates.add("ivatipo");
        else if (code.startsWith("PRODUCT_") || code.startsWith("SHARED_PRODUCT_")) candidates.add("articulo");
        else if (code.equals("TECHNICIAN_RESOLUTIONS_REQUIRED") || code.startsWith("RESOLUTION_")) candidates.addAll(List.of("cliente", "proveedor", "articulo", "vale"));
        return candidates.stream().filter(available::contains).sorted().toList();
    }

    private static boolean numeric(String value) { return value != null && value.matches("-?[0-9]+(?:\\.[0-9]+)?"); }
    private static final class Impact {
        private final JsonNode rule;
        private long matched, changed;
        private Map<String, Object> example;
        private Impact(JsonNode rule) { this.rule = rule; }
    }
}
