package com.tpverp.tools.migration;

import java.util.Map;
import java.util.Set;

/** Operational storage contract; never validates fiscal format or a control character. */
final class DesktopPartyDocument {
    private static final Set<String> TYPES = Set.of("DNI", "NIF", "CIF", "NIE", "PASAPORTE", "OTRO");
    private DesktopPartyDocument() {}

    static String number(Map<String, String> row) {
        if (row.containsKey("targetDocumentNumber")) return nullable(row.get("targetDocumentNumber"));
        String number = nullable(row.get("CIF"));
        return number == null ? nullable(row.get("NumeroIVA")) : number;
    }

    static String nullable(String value) { return value == null || DesktopMigrationSession.customerDocumentKey(value).isEmpty() ? null : value.strip(); }

    static boolean storable(String role, String type, String number) {
        type = nullable(type); number = nullable(number);
        if (number == null) return true; // Writer clears the type together with an absent number.
        return (type == null || TYPES.contains(type) && !("proveedor".equals(role) && "DNI".equals(type)))
                && number.codePointCount(0, number.length()) <= 64
                && number.codePoints().noneMatch(Character::isISOControl);
    }
}
