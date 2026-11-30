package com.tpverp.tools.migration;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Source-bound, verified omissions of operational masters only. Never filters the source reader. */
public final class DesktopPartyOmissions {
    private static final List<String> ROLES = List.of("cliente", "proveedor");
    private final Set<String> rowIds = new LinkedHashSet<>();
    private final Map<String, Set<String>> identities = new LinkedHashMap<>();
    private final Map<String, Long> counts = new LinkedHashMap<>();
    private final List<String> evidence = new ArrayList<>();
    private final Set<String> historyOnlyIdentities = new LinkedHashSet<>();

    private DesktopPartyOmissions() {
        ROLES.forEach(role -> identities.put(role, new LinkedHashSet<>()));
        for (String name : List.of("customers", "suppliers", "supplierContacts", "productSupplierLinks")) counts.put(name, 0L);
    }

    static Map<String, Set<Long>> read(JsonNode plan) {
        Map<String, Set<Long>> result = new LinkedHashMap<>();
        JsonNode selected = plan == null ? null : plan.get("sourceOnlyParties");
        if (selected != null) {
        require(selected.isObject(), "PLAN_SOURCE_ONLY_PARTIES_INVALID");
        for (var entry : selected.properties()) {
            require(ROLES.contains(entry.getKey()) && entry.getValue().isArray()
                    && entry.getValue().size() <= 100000, "PLAN_SOURCE_ONLY_PARTIES_INVALID");
            Set<Long> ordinals = new LinkedHashSet<>();
            for (JsonNode ordinal : entry.getValue()) {
                require(ordinal.isIntegralNumber() && ordinal.canConvertToLong() && ordinal.asLong() > 0
                        && ordinal.asLong() <= 9007199254740991L, "PLAN_SOURCE_ONLY_PARTY_ROW_INVALID");
                require(ordinals.add(ordinal.asLong()), "PLAN_SOURCE_ONLY_PARTY_ROW_DUPLICATE");
            }
            result.put(entry.getKey(), Set.copyOf(ordinals));
        }
        }
        Set<Long> typoCustomers = readTypoCustomers(plan);
        Set<Long> historyOnlyCustomers = readHistoryOnlyCustomers(plan);
        Set<Long> customers = new LinkedHashSet<>(result.getOrDefault("cliente", Set.of()));
        for (long ordinal : typoCustomers)
            require(customers.add(ordinal), "PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT");
        for (long ordinal : historyOnlyCustomers)
            require(customers.add(ordinal), "PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT");
        if (!typoCustomers.isEmpty() || !historyOnlyCustomers.isEmpty()) result.put("cliente", Set.copyOf(customers));
        if (plan != null && plan.path("partyReviews").isArray()) for (JsonNode review : plan.path("partyReviews")) {
            for (JsonNode member : review.path("members")) {
                if (member.isTextual() && member.asText().matches("cliente:[1-9][0-9]{0,15}"))
                    require(!typoCustomers.contains(Long.parseLong(member.asText().substring(8)))
                            && !historyOnlyCustomers.contains(Long.parseLong(member.asText().substring(8))), "PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT");
            }
        }
        return Map.copyOf(result);
    }

    static Set<Long> readTypoCustomers(JsonNode plan) {
        return readCustomers(plan, "sourceOnlyTypoCustomers", "PLAN_SOURCE_ONLY_TYPO_CUSTOMER");
    }

    static Set<Long> readHistoryOnlyCustomers(JsonNode plan) {
        return readCustomers(plan, "historyOnlyCustomers", "PLAN_HISTORY_ONLY_CUSTOMER");
    }

    private static Set<Long> readCustomers(JsonNode plan, String property, String code) {
        if (plan == null || !plan.has(property)) return Set.of();
        JsonNode selected = plan.path(property);
        require(selected.isArray() && selected.size() <= 100000, code + "S_INVALID");
        Set<Long> result = new LinkedHashSet<>();
        for (JsonNode ordinal : selected) {
            require(ordinal.isIntegralNumber() && ordinal.canConvertToLong() && ordinal.asLong() > 0
                    && ordinal.asLong() <= 9007199254740991L, code + "_ROW_INVALID");
            require(result.add(ordinal.asLong()), code + "_ROW_DUPLICATE");
        }
        return Set.copyOf(result);
    }

    public static DesktopPartyOmissions inspect(DesktopMigrationSession session, JsonNode plan) {
        if (plan != null) session.planSha256(plan); // Includes the copy's SHA-256 and strict shape validation.
        var result = new DesktopPartyOmissions();
        var selected = read(plan);
        Set<Long> typoCustomers = readTypoCustomers(plan);
        Set<Long> historyOnlyCustomers = readHistoryOnlyCustomers(plan);
        Set<String> typoIdentities = new LinkedHashSet<>();
        if (selected.values().stream().allMatch(Set::isEmpty)) return result;
        for (String role : ROLES) {
            Set<Long> ordinals = selected.getOrDefault(role, Set.of());
            if (ordinals.isEmpty()) continue;
            require(session.schemaColumns().containsKey(role), "PLAN_SOURCE_ONLY_PARTY_ROW_MISSING");
            Map<String, Long> occurrences = new LinkedHashMap<>();
            Set<Long> found = new LinkedHashSet<>();
            session.forEachTable(role, plan, row -> {
                String id = normalized(row.source().get("EmpresaID"));
                occurrences.merge(id, 1L, Long::sum);
                long ordinal = Long.parseLong(row.sourceRowId().substring(role.length() + 1));
                if (!ordinals.contains(ordinal)) return;
                require(!id.isBlank() && !"0".equals(id), "PLAN_SOURCE_ONLY_PARTY_IDENTITY_INVALID");
                boolean typo = "cliente".equals(role) && typoCustomers.contains(ordinal);
                boolean historyOnly = "cliente".equals(role) && historyOnlyCustomers.contains(ordinal);
                if (!typo && !historyOnly) require(blank(row.source().get("CIF")) && blank(row.source().get("NumeroIVA")), "PLAN_SOURCE_ONLY_PARTY_DOCUMENT_PRESENT");
                if (typo) typoIdentities.add(id);
                if (historyOnly) result.historyOnlyIdentities.add(id);
                found.add(ordinal); result.rowIds.add(row.sourceRowId()); result.identities.get(role).add(id);
                result.increment("cliente".equals(role) ? "customers" : "suppliers");
                result.evidence.add((typo ? "operator-confirmed-typo\t" : historyOnly ? "operator-confirmed-history-only\t" : "")
                        + role + "\t" + ordinal + "\t" + id);
                String contact = row.result().get(row.result().containsKey("targetContactName") ? "targetContactName" : "PersonaContacto");
                if ("proveedor".equals(role) && !blank(contact)) {
                    result.increment("supplierContacts"); result.evidence.add("contact\t" + ordinal + "\t" + id);
                }
            });
            require(found.equals(ordinals), "PLAN_SOURCE_ONLY_PARTY_ROW_MISSING");
            for (String id : result.identities.get(role)) require(occurrences.get(id) == 1, "PLAN_SOURCE_ONLY_PARTY_IDENTITY_AMBIGUOUS");
        }
        if (!typoIdentities.isEmpty()) DesktopTypoCustomerEvidence.verify(session, typoIdentities);
        if (!result.historyOnlyIdentities.isEmpty()) DesktopTypoCustomerEvidence.verifyHistoryOnly(session, result.historyOnlyIdentities);
        for (String table : List.of("ticketsincobrado", "otrosincobrado", "otrosinpagado", "clientediariototal", "proveedordiariototal", "punto", "vale")) {
            if (!session.schemaColumns().containsKey(table)) continue;
            session.forEachTable(table, plan, row -> {
                String role = Set.of("otrosinpagado", "proveedordiariototal").contains(table) ? "proveedor" : "cliente";
                boolean linked = result.excludes(role, row.source().get("EmpresaID"))
                        || result.excludes("cliente", row.source().get("ClienteID"))
                        || result.excludes("proveedor", row.source().get("ProveedorID"))
                        || result.excludes("cliente", row.result().get("targetLoyaltyCustomerId"));
                if (!linked) return;
                if (Set.of("clientediariototal", "proveedordiariototal").contains(table)) {
                    try { if (new java.math.BigDecimal(row.source().get("Total")).signum() == 0) return; }
                    catch (RuntimeException ignored) { /* Missing or malformed balances cannot authorize omission. */ }
                }
                throw DesktopMigrationTransform.invalid("PLAN_SOURCE_ONLY_PARTY_ECONOMIC_LINK");
            });
        }
        if (session.schemaColumns().containsKey("articulo")) session.forEachTable("articulo", plan, row -> {
            String supplier = row.result().get("EmpresaID");
            if (result.excludes("proveedor", supplier)) {
                result.increment("productSupplierLinks");
                result.evidence.add("link\t" + row.sourceRowId() + "\t" + normalized(row.source().get("ArticuloID")) + "\t" + normalized(supplier));
            }
        });
        return result;
    }

    public boolean excludes(String table, String sourceId) { return identities.getOrDefault(table, Set.of()).contains(normalized(sourceId)); }
    public boolean excludesRow(String sourceRowId) { return rowIds.contains(sourceRowId); }
    public boolean historyOnlyCustomer(String sourceId) { return historyOnlyIdentities.contains(normalized(sourceId)); }
    public Map<String, Long> counts() { return Map.copyOf(counts); }
    public Map<String, Object> audit() {
        Map<String, Object> result = new LinkedHashMap<>(counts);
        result.put("status", "SOLO_ORIGEN");
        if (!historyOnlyIdentities.isEmpty()) result.put("historyOnlyCustomers", (long) historyOnlyIdentities.size());
        result.put("evidenceSha256", MigrationImportSql.sha256(String.join("\n", evidence.stream().sorted().toList()).getBytes(StandardCharsets.UTF_8)));
        return Map.copyOf(result);
    }
    private void increment(String name) { counts.merge(name, 1L, Long::sum); }
    private static String normalized(String value) { return LegacyOpeningDebtPlan.normalize(value); }
    private static boolean blank(String value) { return DesktopMigrationTransform.blank(value); }
    private static void require(boolean condition, String code) { DesktopMigrationTransform.require(condition, code); }
}
