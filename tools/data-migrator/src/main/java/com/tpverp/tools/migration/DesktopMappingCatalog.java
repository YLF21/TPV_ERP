package com.tpverp.tools.migration;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Closed destination contract: every published target is consumed by the master writer. */
public final class DesktopMappingCatalog {
    private static final Map<String, List<Target>> CATALOG = java.util.stream.Stream.of(
            "articulo", "cliente", "proveedor", "almacen", "articuloclase", "stock")
            .collect(java.util.stream.Collectors.toUnmodifiableMap(table -> table, DesktopMappingCatalog::buildTargets));
    private DesktopMappingCatalog() {}

    public record Target(String field, String label, String valueType, List<String> defaultSourceFields,
                         boolean required, int maxLength, List<String> allowedValues) {}

    public static List<Target> targets(String table) {
        return CATALOG.getOrDefault(table, List.of());
    }

    private static List<Target> buildTargets(String table) {
        List<Target> result = new ArrayList<>();
        switch (table) {
            case "articulo" -> {
                text(result, "targetName", true, 255, "NombreES", "NombreCN");
                text(result, "targetDescription", false, 0, "Descripcion");
                text(result, "targetComments", false, 0, "Observacion");
                add(result, "targetCategoryId", "REFERENCE", true, 200, List.of(), "ClaseID");
                add(result, "targetTaxId", "REFERENCE", true, 200, List.of());
                for (var price : Map.of("targetRetailPrice", "PrecioDetalle", "targetWholesalePrice", "PrecioMayor",
                        "targetMemberPrice", "PrecioSocio", "targetCostPrice", "PrecioCoste", "targetOfferPrice", "PrecioOferta").entrySet()) {
                    add(result, price.getKey(), "DECIMAL", true, 64, List.of(), price.getValue());
                }
                enumeration(result, "targetUnit", "UNIT", "WEIGHT", "SERVICE");
                enumeration(result, "targetTaxesIncluded", "true", "false");
                enumeration(result, "targetPriceUseMode", "NORMAL", "OFFER_PRICE");
                add(result, "targetOfferStartsOn", "DATE", false, 10, List.of());
                add(result, "targetOfferEndsOn", "DATE", false, 10, List.of());
            }
            case "cliente", "proveedor" -> {
                text(result, "targetName", true, 255, "NombreES", "NombreCN");
                text(result, "targetAddress", false, 255, "Domicilio");
                text(result, "targetPostalCode", false, 16, "CodigoPostal");
                text(result, "targetCity", false, 128, "Poblacion");
                text(result, "targetProvince", false, 128, "Provincia");
                add(result, "targetCountry", "COUNTRY", false, 2, List.of(), "CountryID");
                text(result, "targetPhone", false, 64, "Telefono");
                text(result, "targetEmail", false, 320, "Email");
                text(result, "targetComments", false, 0, "Observacion");
                add(result, "targetDocumentType", "ENUM", false, 16,
                        "cliente".equals(table) ? List.of("DNI", "NIF", "CIF", "NIE", "PASAPORTE", "OTRO")
                                : List.of("NIF", "CIF", "NIE", "PASAPORTE", "OTRO"));
                text(result, "targetDocumentNumber", false, 64, "CIF", "NumeroIVA");
                if ("proveedor".equals(table)) {
                    text(result, "targetTradeName", false, 255, "NombreCN");
                    text(result, "targetContactName", false, 255, "PersonaContacto");
                    text(result, "targetContactPhone", false, 64, "Telefono2");
                }
            }
            case "almacen", "articuloclase" -> {
                text(result, "targetName", true, 128, "NombreES", "NombreCN");
                if ("articuloclase".equals(table)) add(result, "targetTaxId", "REFERENCE", true, 200, List.of(), "IVAID");
            }
            case "stock" -> add(result, "targetWarehouseId", "REFERENCE", true, 200, List.of(), "AlmacenID");
            default -> { /* Immutable history, operational conversion and unmapped tables have no generic writes. */ }
        }
        return result.stream().sorted(java.util.Comparator.comparing(Target::field)).toList();
    }

    static Target target(String table, String field) {
        return targets(table).stream().filter(item -> item.field().equals(field)).findFirst().orElse(null);
    }

    static String protectedReason(String table, String column) {
        if (DesktopMigrationSession.masked(column)) return "CREDENTIAL_FIELD";
        if (column.toLowerCase(Locale.ROOT).matches(".*(usuario|login|permiso|licencia|config|privatekey|certificate).*")) return "TECHNICAL_FIELD";
        return targets(table).isEmpty() ? "TABLE_READ_ONLY" : "";
    }

    /** Validate/normalize explicit mappings once, before both preview and writer consume them. */
    static String normalize(String table, String field, String raw) {
        Target target = target(table, field);
        DesktopMigrationTransform.require(target != null, "PLAN_TARGET_TABLE_INVALID");
        String value = raw == null || raw.isBlank() ? null : raw.strip();
        DesktopMigrationTransform.require(!target.required() || value != null, "MAPPING_REQUIRED_VALUE_MISSING");
        if (value == null) return null;
        DesktopMigrationTransform.require(value.indexOf('\0') < 0, "MAPPING_TEXT_INVALID");
        DesktopMigrationTransform.require(target.maxLength() == 0 || value.codePointCount(0, value.length()) <= target.maxLength(), "MAPPING_VALUE_TOO_LONG");
        if ("COUNTRY".equals(target.valueType())) {
            DesktopMigrationTransform.require(value.matches("[A-Za-z]{2}"), "MAPPING_COUNTRY_INVALID");
            value = value.toUpperCase(Locale.ROOT);
        }
        if ("DATE".equals(target.valueType())) {
            try { value = java.time.LocalDate.parse(value).toString(); }
            catch (java.time.format.DateTimeParseException exception) { throw DesktopMigrationTransform.invalid("MAPPING_DATE_INVALID"); }
        }
        return value;
    }

    private static void text(List<Target> result, String field, boolean required, int length, String... source) {
        add(result, field, "TEXT", required, length, List.of(), source);
    }
    private static void enumeration(List<Target> result, String field, String... values) {
        add(result, field, "ENUM", true, 32, List.of(values));
    }
    private static void add(List<Target> result, String field, String type, boolean required, int length,
                            List<String> allowed, String... source) {
        result.add(new Target(field, field, type, List.of(source), required, length, allowed));
    }
}
