package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import tools.jackson.databind.JsonNode;

/** Pure transformation shared by the preview and any future destination writer. */
public final class DesktopMigrationTransform {
    private static final Set<String> MUTABLE_TABLES = Set.of("articulo", "stock", "cliente", "proveedor", "almacen", "articuloclase", "punto");

    public record Issue(String code, String severity, String field) {}
    public record Change(String field, String before, String after, String rule) {}
    public record Preview(String sourceRowId, Map<String, String> source, Map<String, String> result,
                          List<Change> changes, List<Issue> issues) {}

    public void validatePlan(JsonNode plan, String sourceHash, Map<String, List<String>> schema) {
        require(plan != null && plan.isObject() && plan.path("version").asInt() == 1, "PLAN_VERSION_INVALID");
        require(sourceHash.equalsIgnoreCase(plan.path("sourceSha256").asText()), "PLAN_SOURCE_MISMATCH");
        DesktopCustomerCountryConversion.read(plan);
        DesktopOpenPriceBootstrap.validateShape(plan);
        DesktopSourceOnlyTables.read(plan);
        DesktopPartyOmissions.read(plan);
        DesktopPartyReviews.validateShape(plan);
        require(plan.path("rules").isArray() && plan.path("rules").size() <= 1000, "PLAN_RULES_INVALID");
        Set<String> ids = new LinkedHashSet<>();
        Set<String> columnSources = new LinkedHashSet<>();
        Set<String> columnTargets = new LinkedHashSet<>();
        Map<String, Integer> targetWrites = new LinkedHashMap<>();
        for (JsonNode rule : plan.path("rules")) {
            String id = required(rule, "id");
            require(ids.add(id), "PLAN_RULE_ID_DUPLICATE");
            String table = required(rule, "table");
            require(schema.containsKey(table) && (MUTABLE_TABLES.contains(table)
                    || DesktopAddressFieldOmission.TYPE.equals(rule.path("type").asText()) && DesktopAddressFieldOmission.TABLES.contains(table)), "PLAN_TABLE_READ_ONLY");
            List<String> columns = schema.get(table);
            switch (required(rule, "type")) {
                case DesktopAddressFieldOmission.TYPE -> DesktopAddressFieldOmission.validate(rule, columns);
                case "PRODUCT_IDENTIFIER" -> {
                    require("articulo".equals(table), "PLAN_IDENTIFIER_TABLE_INVALID");
                    require(Set.of("KEEP", "SWAP", "COPY_BARCODE_TO_CODE").contains(required(rule, "mode")), "PLAN_IDENTIFIER_MODE_INVALID");
                    require(columns.contains("ArticuloID") && columns.contains("CodigoBarra"), "PLAN_IDENTIFIER_FIELDS_MISSING");
                }
                case "POINTS_TO_LOYALTY" -> {
                    require("punto".equals(table), "PLAN_POINTS_TABLE_INVALID");
                    require("LOYALTY".equals(required(rule, "destination")), "PLAN_POINTS_DESTINATION_INVALID");
                    field(rule, "pointsField", columns); field(rule, "customerField", columns);
                    if (rule.hasNonNull("expiryField") && !rule.path("expiryField").asText().isBlank()) field(rule, "expiryField", columns);
                    positive(rule, "pointsPerUnit"); positive(rule, "eurosPerUnit");
                    rounding(rule);
                }
                case "FIELD_MAPPING", "COLUMN_MAPPING" -> {
                    boolean columnMapping = "COLUMN_MAPPING".equals(rule.path("type").asText());
                    if (columnMapping) {
                        Set<String> keys = Set.of("id", "table", "type", "sourceField", "targetField");
                        rule.properties().forEach(entry -> require(keys.contains(entry.getKey()), "PLAN_COLUMN_MAPPING_INVALID"));
                        require(columnSources.add(table + ":" + required(rule, "sourceField")), "PLAN_COLUMN_SOURCE_DUPLICATE");
                    }
                    if (!rule.has("constantValue")) field(rule, "sourceField", columns);
                    else require(rule.path("constantValue").isTextual() && !rule.has("mapping"), "PLAN_CONSTANT_INVALID");
                    if (!rule.has("constantValue")) require(DesktopMappingCatalog.protectedReason(table, required(rule, "sourceField")).isEmpty(), "PLAN_SOURCE_FIELD_PROTECTED");
                    String target = required(rule, "targetField");
                    require(!Set.of("targetCode", "targetBarcode").contains(target), "PLAN_IDENTIFIER_RULE_REQUIRED");
                    require(DesktopMappingCatalog.target(table, target) != null, "PLAN_TARGET_TABLE_INVALID");
                    String targetKey = table + ":" + target;
                    targetWrites.merge(targetKey, 1, Integer::sum);
                    if (columnMapping) require(columnTargets.add(targetKey), "PLAN_COLUMN_TARGET_DUPLICATE");
                    if (rule.has("mapping")) {
                        require(rule.path("mapping").isObject(), "PLAN_MAPPING_INVALID");
                        rule.path("mapping").properties().forEach(entry -> require(entry.getValue().isTextual() || entry.getValue().isNull(), "PLAN_MAPPING_INVALID"));
                    }
                }
                case "UNIT_FACTOR" -> {
                    require(Set.of("articulo", "stock").contains(table), "PLAN_UNIT_TABLE_INVALID");
                    positive(rule, "factor");
                    rounding(rule);
                    fields(rule, "quantityFields", columns); fields(rule, "priceFields", columns);
                    require(rule.path("quantityFields").size() + rule.path("priceFields").size() > 0, "PLAN_UNIT_FIELDS_EMPTY");
                    Set<String> quantities = "articulo".equals(table) ? Set.of("MiniStock", "MaxiStock", "CantidadPorUnidad") : Set.of("stock", "MiniStock");
                    for (JsonNode value : rule.path("quantityFields")) require(quantities.contains(value.asText()), "PLAN_QUANTITY_FIELD_INVALID");
                    for (JsonNode value : rule.path("priceFields")) require("articulo".equals(table) && Set.of("PrecioDetalle", "PrecioMayor", "PrecioSocio", "PrecioCoste", "PrecioOferta").contains(value.asText()), "PLAN_PRICE_FIELD_INVALID");
                }
                case "DECIMAL_ROUNDING" -> {
                    require(Set.of("articulo", "stock", "cliente", "proveedor").contains(table), "PLAN_ROUNDING_TABLE_INVALID");
                    rounding(rule); fields(rule, "fields", columns);
                    int scale = Set.of("cliente", "proveedor").contains(table) ? 2 : 3;
                    require(!rule.has("scale") || rule.path("scale").asInt(-1) == scale, "PLAN_ROUNDING_SCALE_INVALID");
                    Set<String> permitted = switch (table) {
                        case "articulo" -> Set.of("PrecioDetalle", "PrecioMayor", "PrecioSocio", "PrecioCoste", "PrecioOferta", "MiniStock", "MaxiStock", "CantidadPorUnidad");
                        case "stock" -> Set.of("stock", "MiniStock");
                        default -> Set.of("Descuento");
                    };
                    require(!rule.path("fields").isEmpty(), "PLAN_ROUNDING_FIELDS_EMPTY");
                    for (JsonNode value : rule.path("fields")) require(permitted.contains(value.asText()), "PLAN_ROUNDING_FIELD_INVALID");
                }
                default -> throw invalid("PLAN_RULE_TYPE_INVALID");
            }
            JsonNode selection = rule.path("selection");
            if (!selection.isMissingNode() && !selection.isNull()) {
                require(selection.isObject(), "PLAN_SELECTION_INVALID");
                if (selection.has("rowIds")) {
                    require(selection.path("rowIds").isArray() && selection.path("rowIds").size() <= 100000, "PLAN_SELECTION_INVALID");
                    for (JsonNode item : selection.path("rowIds")) require(item.isTextual() && item.asText().matches(java.util.regex.Pattern.quote(table) + ":[1-9][0-9]*"), "PLAN_SELECTION_INVALID");
                }
                if (selection.has("query")) require(selection.path("query").isTextual() && selection.path("query").asText().length() <= 200, "PLAN_QUERY_INVALID");
                if (selection.has("filters")) {
                    require(selection.path("filters").isObject(), "PLAN_FILTER_INVALID");
                    selection.path("filters").properties().forEach(entry -> require(columns.contains(entry.getKey()) && !DesktopMigrationSession.masked(entry.getKey()), "PLAN_FILTER_INVALID"));
                }
            }
        }
        for (String target : columnTargets) require(targetWrites.get(target) == 1, "PLAN_COLUMN_TARGET_DUPLICATE");
    }

    public Preview apply(String table, String sourceRowId, Map<String, String> source, JsonNode plan) {
        return apply(table, sourceRowId, source, plan, false);
    }

    Preview apply(String table, String sourceRowId, Map<String, String> source, JsonNode plan, boolean omitFiscal) {
        Map<String, String> result = new LinkedHashMap<>(source);
        List<Change> changes = new ArrayList<>(); List<Issue> issues = new ArrayList<>();
        if ("articulo".equals(table)) {
            result.put("targetCode", source.get("ArticuloID"));
            result.put("targetBarcode", source.get("CodigoBarra"));
        }
        if (plan != null && plan.path("rules").isArray()) {
            Set<String> touched = new LinkedHashSet<>();
            for (JsonNode rule : plan.path("rules")) {
                if (!table.equals(rule.path("table").asText()) || !selected(sourceRowId, source, rule.path("selection"))) continue;
                if (omitFiscal && Set.of("cliente", "proveedor").contains(table)
                        && Set.of("targetDocumentType", "targetDocumentNumber").contains(rule.path("targetField").asText())) continue;
                try {
                    // Column assignment always reads the immutable source, not earlier derived values.
                    Map<String, String> proposed = transformed("COLUMN_MAPPING".equals(rule.path("type").asText()) ? source : result, rule);
                    for (var entry : proposed.entrySet()) {
                        if (!touched.add(entry.getKey()) && !"DECIMAL_ROUNDING".equals(rule.path("type").asText())) {
                            issues.add(new Issue("OVERLAPPING_RULES", "BLOCKING", entry.getKey())); continue;
                        }
                        boolean firstAssignment = !result.containsKey(entry.getKey());
                        String before = result.get(entry.getKey());
                        if (firstAssignment) {
                            var target = DesktopMappingCatalog.target(table, entry.getKey());
                            if (target != null) before = target.defaultSourceFields().stream().map(result::get)
                                    .filter(value -> !blank(value)).findFirst().orElse(null);
                            if (DesktopAddressFieldOmission.TYPE.equals(rule.path("type").asText())) before = source.get(rule.path("sourceField").asText());
                        }
                        result.put(entry.getKey(), entry.getValue());
                        if (firstAssignment || !java.util.Objects.equals(before, entry.getValue())) changes.add(new Change(entry.getKey(), before, entry.getValue(), rule.path("id").asText()));
                        if (DesktopAddressFieldOmission.TYPE.equals(rule.path("type").asText())) issues.add(new Issue(DesktopAddressFieldOmission.WARNING, "WARNING", entry.getKey()));
                    }
                } catch (IllegalArgumentException | ArithmeticException exception) {
                    String code = exception instanceof ArithmeticException ? "DECIMAL_PRECISION_REQUIRES_DECISION" : exception.getMessage();
                    issues.add(new Issue(code, "BLOCKING", DesktopAddressFieldOmission.TYPE.equals(rule.path("type").asText()) ? rule.path("targetField").asText() : rule.path("type").asText()));
                }
            }
        }
        if ("articulo".equals(table)) {
            validateOffer(result, issues);
            Map.of("targetRetailPrice", "PrecioDetalle", "targetWholesalePrice", "PrecioMayor",
                    "targetMemberPrice", "PrecioSocio", "targetCostPrice", "PrecioCoste").forEach((target, original) -> {
                if (!result.containsKey(target) && result.containsKey(original)) result.put(target, result.get(original));
            });
            for (String price : List.of("targetRetailPrice", "targetWholesalePrice", "targetMemberPrice", "targetCostPrice")) {
                if (result.containsKey(price)) validateDecimal(result.get(price), price, 3, false, issues);
            }
            String offerPriceField = blank(result.get("targetOfferPrice")) ? "PrecioOferta" : "targetOfferPrice";
            if (result.containsKey(offerPriceField) || "OFFER_PRICE".equals(result.get("targetPriceUseMode"))) {
                validateDecimal(result.get(offerPriceField), offerPriceField, 3, false, issues);
                validateOptionalPrice(result.get(offerPriceField), offerPriceField, "OFFER_PRICE".equals(result.get("targetPriceUseMode")), issues);
            }
            for (String optionalPrice : List.of("targetWholesalePrice", "targetMemberPrice")) {
                if (result.containsKey(optionalPrice)) validateOptionalPrice(result.get(optionalPrice), optionalPrice, false, issues);
            }
            for (String quantity : List.of("MiniStock", "MaxiStock", "CantidadPorUnidad")) {
                if (result.containsKey(quantity)) validateDecimal(result.get(quantity), quantity, 3, true, issues);
            }
            if (blank(result.get("targetCode"))) issues.add(new Issue("PRODUCT_CODE_MISSING", "BLOCKING", "targetCode"));
            if (same(result.get("targetCode"), result.get("targetBarcode")) && !blank(result.get("targetCode"))) {
                result.put("targetBarcode", null);
                issues.add(new Issue("REDUNDANT_BARCODE_OMITTED", "WARNING", "targetBarcode"));
            }
        }
        if ("stock".equals(table)) for (String quantity : List.of("stock", "MiniStock")) {
            if (result.containsKey(quantity)) validateDecimal(result.get(quantity), quantity, 3, true, issues);
        }
        if ("proveedor".equals(table) && !blank(result.get("targetContactPhone"))) {
            String contactName = result.get(result.containsKey("targetContactName") ? "targetContactName" : "PersonaContacto");
            if (blank(contactName)) issues.add(new Issue("MAPPING_CONTACT_NAME_REQUIRED", "BLOCKING", "targetContactPhone"));
        }
        return new Preview(sourceRowId, java.util.Collections.unmodifiableMap(new LinkedHashMap<>(source)), result, changes, issues);
    }

    private Map<String, String> transformed(Map<String, String> source, JsonNode rule) {
        Map<String, String> values = new LinkedHashMap<>();
        switch (rule.path("type").asText()) {
            case DesktopAddressFieldOmission.TYPE -> values.putAll(DesktopAddressFieldOmission.apply(source, rule));
            case "PRODUCT_IDENTIFIER" -> {
                String code = source.get("ArticuloID"); String barcode = source.get("CodigoBarra");
                switch (rule.path("mode").asText()) {
                    case "KEEP" -> { values.put("targetCode", code); values.put("targetBarcode", barcode); }
                    case "SWAP" -> { require(!blank(barcode), "BARCODE_REQUIRED_FOR_SWAP"); values.put("targetCode", barcode); values.put("targetBarcode", code); }
                    case "COPY_BARCODE_TO_CODE" -> { require(!blank(barcode), "BARCODE_REQUIRED_FOR_COPY"); values.put("targetCode", barcode); values.put("targetBarcode", null); }
                    default -> throw invalid("PLAN_IDENTIFIER_MODE_INVALID");
                }
            }
            case "FIELD_MAPPING", "COLUMN_MAPPING" -> {
                String old = rule.has("constantValue") ? rule.path("constantValue").asText() : source.get(rule.path("sourceField").asText());
                JsonNode mapping = rule.path("mapping");
                if (!mapping.isMissingNode()) {
                    require(old != null && mapping.has(old), "MAPPING_VALUE_UNRESOLVED");
                    old = mapping.path(old).isNull() ? null : mapping.path(old).asText();
                }
                String target = rule.path("targetField").asText();
                old = DesktopMappingCatalog.normalize(rule.path("table").asText(), target, old);
                if ("targetDocumentType".equals(target)) require(old != null && Set.of("DNI", "NIF", "CIF", "NIE", "PASAPORTE", "OTRO").contains(old), "FISCAL_DOCUMENT_TYPE_INVALID");
                if ("targetDocumentType".equals(target) && "proveedor".equals(rule.path("table").asText())) require(!"DNI".equals(old), "SUPPLIER_DOCUMENT_TYPE_INVALID");
                if ("targetTaxesIncluded".equals(target)) require(old != null && Set.of("true", "false").contains(old), "PRODUCT_TAX_INCLUDED_INVALID");
                if ("targetPriceUseMode".equals(target)) require(old != null && Set.of("NORMAL", "OFFER_PRICE").contains(old), "PRODUCT_OFFER_MODE_INVALID");
                if ("targetUnit".equals(target)) require(old != null && Set.of("UNIT", "WEIGHT", "SERVICE").contains(old), "PRODUCT_UNIT_INVALID");
                if (target.endsWith("Price")) { BigDecimal price = decimal(old); require(price.signum() >= 0, "PRODUCT_PRICE_NEGATIVE"); old = price.setScale(3, RoundingMode.UNNECESSARY).toPlainString(); }
                values.put(target, old);
            }
            case "UNIT_FACTOR" -> {
                BigDecimal factor = positive(rule, "factor");
                for (JsonNode field : rule.path("quantityFields")) values.put(field.asText(), decimal(source.get(field.asText())).multiply(factor).toPlainString());
                for (JsonNode field : rule.path("priceFields")) values.put(field.asText(), decimal(source.get(field.asText())).divide(factor, 3, rounding(rule)).toPlainString());
            }
            case "DECIMAL_ROUNDING" -> {
                int scale = Set.of("cliente", "proveedor").contains(rule.path("table").asText()) ? 2 : 3;
                for (JsonNode field : rule.path("fields")) values.put(field.asText(), decimal(source.get(field.asText())).setScale(scale, rounding(rule)).toPlainString());
            }
            case "POINTS_TO_LOYALTY" -> {
                BigDecimal points = decimal(source.get(rule.path("pointsField").asText()));
                require(points.signum() >= 0, "NEGATIVE_POINTS_REQUIRE_DECISION");
                require(points.stripTrailingZeros().scale() <= 0, "POINTS_SOURCE_INTEGER_REQUIRED");
                require(points.compareTo(BigDecimal.valueOf(Long.MAX_VALUE)) <= 0, "POINTS_SOURCE_OUT_OF_RANGE");
                String customer = source.get(rule.path("customerField").asText());
                require(!blank(customer), "POINTS_CUSTOMER_MISSING");
                BigDecimal euros = points.multiply(positive(rule, "eurosPerUnit")).divide(positive(rule, "pointsPerUnit"), 2, rounding(rule));
                String expiry = source.get(rule.path("expiryField").asText());
                if (!blank(expiry) && !"0000-00-00".equals(expiry)) {
                    try { expiry = LocalDate.parse(expiry).toString(); } catch (RuntimeException ex) { throw invalid("POINTS_EXPIRY_INVALID"); }
                } else expiry = null;
                values.put("targetLoyaltyCustomerId", customer);
                values.put("targetLoyaltyBalance", euros.toPlainString());
                values.put("targetLoyaltyExpiry", expiry);
                values.put("targetLoyaltyPointsRemaining", "0");
                values.put("convertedSourcePoints", points.toPlainString());
            }
            default -> throw invalid("PLAN_RULE_TYPE_INVALID");
        }
        return values;
    }

    static boolean selected(String rowId, Map<String, String> source, JsonNode selection) {
        if (selection.isMissingNode() || selection.isNull()) return true;
        if (selection.has("rowIds")) {
            boolean found = false; for (JsonNode id : selection.path("rowIds")) if (rowId.equals(id.asText())) { found = true; break; }
            if (!found) return false;
        }
        String query = selection.path("query").asText("").toLowerCase(Locale.ROOT);
        if (!query.isBlank() && source.values().stream().filter(java.util.Objects::nonNull).noneMatch(value -> value.toLowerCase(Locale.ROOT).contains(query))) return false;
        for (var filter : selection.path("filters").properties()) if (!java.util.Objects.equals(source.get(filter.getKey()), filter.getValue().isNull() ? null : filter.getValue().asText())) return false;
        return true;
    }

    private static void validateDecimal(String value, String field, int scale, boolean negativeAllowed, List<Issue> issues) {
        try {
            BigDecimal parsed = decimal(value); parsed.setScale(scale, RoundingMode.UNNECESSARY);
            if (!negativeAllowed && parsed.signum() < 0) issues.add(new Issue("PRODUCT_PRICE_NEGATIVE", "BLOCKING", field));
        } catch (ArithmeticException exception) { issues.add(new Issue("DECIMAL_PRECISION_REQUIRES_DECISION", "BLOCKING", field)); }
        catch (IllegalArgumentException exception) { issues.add(new Issue("DECIMAL_INVALID", "BLOCKING", field)); }
    }

    private static void validateOffer(Map<String, String> result, List<Issue> issues) {
        String mode = result.get("targetPriceUseMode");
        String originalFlag = result.get("Oferta");
        boolean legacyOffer = originalFlag != null && Set.of("1", "-1", "true").contains(originalFlag.toLowerCase(Locale.ROOT));
        boolean explicitFields = !blank(result.get("targetOfferStartsOn")) || !blank(result.get("targetOfferEndsOn")) || !blank(result.get("targetOfferPrice"));
        if (blank(mode)) {
            if (legacyOffer || explicitFields) issues.add(new Issue("PRODUCT_OFFER_CONFIGURATION_REQUIRED", "BLOCKING", "targetPriceUseMode"));
            return;
        }
        if ("NORMAL".equals(mode)) {
            if (explicitFields) issues.add(new Issue("PRODUCT_OFFER_FIELDS_WITH_NORMAL_MODE", "BLOCKING", "targetPriceUseMode"));
            return;
        }
        if (!"OFFER_PRICE".equals(mode)) { issues.add(new Issue("PRODUCT_OFFER_MODE_INVALID", "BLOCKING", "targetPriceUseMode")); return; }
        String start = result.get("targetOfferStartsOn"); String end = result.get("targetOfferEndsOn");
        if (blank(start)) { issues.add(new Issue("PRODUCT_OFFER_START_REQUIRED", "BLOCKING", "targetOfferStartsOn")); return; }
        try {
            LocalDate startDate = LocalDate.parse(start);
            if (!blank(end) && LocalDate.parse(end).isBefore(startDate)) issues.add(new Issue("PRODUCT_OFFER_DATES_INVALID", "BLOCKING", "targetOfferEndsOn"));
        } catch (java.time.format.DateTimeParseException exception) { issues.add(new Issue("PRODUCT_OFFER_DATE_INVALID", "BLOCKING", "targetOfferStartsOn")); }
    }

    private static RoundingMode rounding(JsonNode rule) {
        return switch (rule.path("rounding").asText("EXACT")) {
            case "EXACT" -> RoundingMode.UNNECESSARY;
            case "HALF_UP" -> RoundingMode.HALF_UP;
            case "DOWN" -> RoundingMode.DOWN;
            default -> throw invalid("PLAN_ROUNDING_MODE_INVALID");
        };
    }

    private static void validateOptionalPrice(String value, String field, boolean required, List<Issue> issues) {
        try {
            BigDecimal amount = decimal(value);
            if ((required || amount.signum() > 0) && amount.compareTo(new BigDecimal("0.01")) < 0) {
                issues.add(new Issue(required ? "PRODUCT_OFFER_PRICE_INVALID" : "PRODUCT_OPTIONAL_PRICE_MINIMUM", "BLOCKING", field));
            }
        } catch (IllegalArgumentException ignored) {
            // validateDecimal reports the malformed source without returning its contents.
        }
    }

    static String required(JsonNode node, String field) { String value = node.path(field).asText(""); require(!value.isBlank() && value.length() <= 200, "PLAN_FIELD_REQUIRED"); return value; }
    private static void field(JsonNode rule, String key, List<String> columns) { String value = required(rule, key); require(columns.contains(value) && !DesktopMigrationSession.masked(value), "PLAN_SOURCE_FIELD_INVALID"); }
    private static void fields(JsonNode rule, String key, List<String> columns) { require(rule.path(key).isArray(), "PLAN_FIELDS_INVALID"); for (JsonNode value : rule.path(key)) require(columns.contains(value.asText()) && !DesktopMigrationSession.masked(value.asText()), "PLAN_SOURCE_FIELD_INVALID"); }
    private static BigDecimal positive(JsonNode node, String field) { BigDecimal value = decimal(required(node, field)); require(value.signum() > 0 && value.precision() <= 18 && value.scale() <= 8, "PLAN_RATIO_INVALID"); return value; }
    private static BigDecimal decimal(String value) { try { require(value != null && value.length() <= 64, "DECIMAL_INVALID"); return new BigDecimal(value); } catch (NumberFormatException ex) { throw invalid("DECIMAL_INVALID"); } }
    static boolean blank(String value) { return value == null || value.isBlank(); }
    static boolean same(String first, String second) { return first != null && second != null && first.strip().equalsIgnoreCase(second.strip()); }
    static void require(boolean condition, String code) { if (!condition) throw invalid(code); }
    static IllegalArgumentException invalid(String code) { return new IllegalArgumentException(code); }
}
