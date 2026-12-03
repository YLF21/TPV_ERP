package com.tpverp.tools.migration;

import java.util.UUID;
import java.util.function.Predicate;

/** Disambiguates only display names; source ClaseID and native category codes stay unchanged. */
final class CategoryImportNames {
    private static final int MAX_CODE_POINTS = 128;

    private CategoryImportNames() {}

    static String choose(String sourceName, String sourceId, UUID targetId, Predicate<String> occupied) {
        if (length(sourceName) <= MAX_CODE_POINTS && !occupied.test(sourceName)) return sourceName;
        String suffix = " [origen " + sourceId + "]";
        if (length(suffix) <= 48) {
            String candidate = shortened(sourceName, MAX_CODE_POINTS - length(suffix)) + suffix;
            if (!occupied.test(candidate)) return candidate;
        }
        String fallback = " [origen " + targetId + "]";
        String candidate = shortened(sourceName, MAX_CODE_POINTS - length(fallback)) + fallback;
        if (occupied.test(candidate)) throw new IllegalStateException("CATEGORY_NAME_COLLISION_UNRESOLVED");
        return candidate;
    }

    private static int length(String value) { return value.codePointCount(0, value.length()); }

    private static String shortened(String value, int limit) {
        return value.substring(0, value.offsetByCodePoints(0, Math.min(length(value), limit))).stripTrailing();
    }
}
