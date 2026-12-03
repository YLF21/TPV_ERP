package com.tpverp.tools.migration;

import java.util.UUID;
import java.util.function.Predicate;

/** Display-name disambiguation only. Warehouse identity remains the source AlmacenID mapping. */
final class WarehouseImportNames {
    private static final int MAX_CODE_POINTS = 128;

    private WarehouseImportNames() {}

    static String choose(String sourceName, String sourceId, UUID targetId, Predicate<String> occupied) {
        if (length(sourceName) <= MAX_CODE_POINTS && !occupied.test(sourceName)) return sourceName;
        String readable = " [origen " + sourceId + "]";
        if (length(readable) <= 48) {
            String candidate = shortened(sourceName, MAX_CODE_POINTS - length(readable)) + readable;
            if (!occupied.test(candidate)) return candidate;
        }
        String fallback = " [origen " + targetId + "]";
        String candidate = shortened(sourceName, MAX_CODE_POINTS - length(fallback)) + fallback;
        if (occupied.test(candidate)) throw new IllegalStateException("WAREHOUSE_NAME_COLLISION_UNRESOLVED");
        return candidate;
    }

    private static int length(String value) { return value.codePointCount(0, value.length()); }

    private static String shortened(String value, int limit) {
        int end = value.offsetByCodePoints(0, Math.min(length(value), limit));
        return value.substring(0, end).stripTrailing();
    }
}
