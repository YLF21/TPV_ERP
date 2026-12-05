package com.tpverp.saas.customer;

import java.util.Locale;

public record CustomerDocumentIdentity(String documentType, String documentNumber) {
    /** Optional master data, normalized without declaring fiscal validity. */
    public static CustomerDocumentIdentity master(String rawType, String rawNumber) {
        String number = normalize(rawNumber);
        if (number.length() > 64) throw CustomerIdentityException.invalid();
        if (number.isEmpty()) return new CustomerDocumentIdentity(null, null);
        if (rawType == null || rawType.isBlank()) return new CustomerDocumentIdentity(null, number);
        return registration(rawType, number);
    }

    public static CustomerDocumentIdentity registration(String rawType, String rawNumber) {
        String type = rawType == null ? "NIF" : rawType.trim().toUpperCase(Locale.ROOT);
        type = switch (type) {
            case "CIF" -> "NIF";
            case "OTRO" -> "PASAPORTE";
            default -> type;
        };
        String number = normalize(rawNumber);
        if (number.isEmpty() || number.length() > 64) throw CustomerIdentityException.invalid();
        if (!(type.equals("PASAPORTE") || type.equals("NIE") || type.equals("DNI") || type.equals("NIF"))) {
            throw CustomerIdentityException.invalid();
        }
        return new CustomerDocumentIdentity(type, number);
    }

    /** Keep this key normalization identical to the local ERP and the V53 SQL function. */
    public static String normalize(String value) {
        return value == null ? "" : value.trim().replace(" ", "").replace("-", "")
                .toUpperCase(Locale.ROOT);
    }
}
