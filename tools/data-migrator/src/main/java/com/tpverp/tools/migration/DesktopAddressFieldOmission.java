package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopMigrationTransform.require;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Explicit, source-bound omission of one oversized address component, never a party or address. */
final class DesktopAddressFieldOmission {
    static final String TYPE = "ADDRESS_FIELD_OMISSION";
    static final String WARNING = "ADDRESS_FIELD_OMITTED";
    static final Set<String> TABLES = Set.of("cliente", "proveedor", "clientesucursal", "proveedorsucursal");

    static void validate(JsonNode rule, List<String> columns) {
        require(TABLES.contains(rule.path("table").asText()), "PLAN_ADDRESS_OMISSION_TABLE_INVALID");
        Set<String> keys = Set.of("id", "type", "table", "targetField", "sourceField", "expectedValue", "selection");
        rule.properties().forEach(entry -> require(keys.contains(entry.getKey()), "PLAN_ADDRESS_OMISSION_INVALID"));
        String target = rule.path("targetField").asText();
        String source = rule.path("sourceField").asText();
        require("targetPostalCode".equals(target) ? "CodigoPostal".equals(source)
                : "targetCountry".equals(target) && Set.of("CountryID", "Pais").contains(source), "PLAN_ADDRESS_OMISSION_FIELD_INVALID");
        require(columns.contains(source), "PLAN_SOURCE_FIELD_INVALID");
        JsonNode selection = rule.path("selection");
        require(selection.isObject() && selection.size() == 1 && selection.path("rowIds").isArray()
                && selection.path("rowIds").size() == 1, "PLAN_ADDRESS_OMISSION_SELECTION_REQUIRED");
        require(rule.path("expectedValue").isTextual() && !rule.path("expectedValue").asText().isBlank()
                && rule.path("expectedValue").asText().length() <= 65536, "PLAN_ADDRESS_OMISSION_EXPECTED_REQUIRED");
    }

    static String sourceField(Map<String,String> source, String target) {
        return "targetPostalCode".equals(target) ? "CodigoPostal"
                : DesktopMigrationTransform.blank(source.get("CountryID")) ? "Pais" : "CountryID";
    }

    static Map<String,String> apply(Map<String,String> source, JsonNode rule) {
        String target = rule.path("targetField").asText();
        String field = sourceField(source, target);
        require(field.equals(rule.path("sourceField").asText())
                && Objects.equals(source.get(field), rule.path("expectedValue").asText()), "ADDRESS_OMISSION_SOURCE_CHANGED");
        // An earlier mapping is not an authorization to discard that mapping's result.
        require(!source.containsKey(target), "ADDRESS_OMISSION_MAPPING_CONFLICT");
        String value = source.get(field).strip();
        require(value.codePointCount(0, value.length()) > ("targetPostalCode".equals(target) ? 16 : 2)
                && (!"targetCountry".equals(target) || DesktopPartyImportSafety.isoCountry(value) == null),
                "ADDRESS_OMISSION_VALUE_FITS");
        var result = new java.util.LinkedHashMap<String,String>();
        result.put(target, null);
        return result;
    }

    static boolean omittedCountry(DesktopMigrationTransform.Preview row) {
        return row.issues().stream().anyMatch(issue -> WARNING.equals(issue.code()) && "targetCountry".equals(issue.field()));
    }

    static List<Map<String,String>> candidates(DesktopMigrationTransform.Preview row) {
        if (!TABLES.contains(row.sourceRowId().split(":")[0])) return List.of();
        var result = new java.util.ArrayList<Map<String,String>>();
        for (String target : List.of("targetPostalCode", "targetCountry")) {
            String field = sourceField(row.source(), target);
            String raw = row.source().get(field);
            if (raw == null || raw.strip().codePointCount(0, raw.strip().length()) <= ("targetCountry".equals(target) ? 2 : 16)
                    || "targetCountry".equals(target) && DesktopPartyImportSafety.isoCountry(raw.strip()) != null) continue;
            boolean applied = row.issues().stream().anyMatch(issue -> WARNING.equals(issue.code()) && target.equals(issue.field()));
            if (!row.result().containsKey(target) || applied)
                result.add(Map.of("targetField", target, "sourceField", field, "expectedValue", raw));
        }
        return List.copyOf(result);
    }
}
