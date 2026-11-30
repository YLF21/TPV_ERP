package com.tpverp.backend.migration.history;

import java.time.LocalDate;

public record MigrationHistoryFilter(
        MigrationHistoryCategory category,
        LocalDate dateFrom,
        LocalDate dateTo,
        String query,
        String productQuery) {

    private static final int MAX_QUERY_LENGTH = 200;
    private static final int MAX_PRODUCT_QUERY_LENGTH = 255;

    public MigrationHistoryFilter {
        query = normalize(
                query, MAX_QUERY_LENGTH, "migration.history.error.query_too_long");
        productQuery = normalize(
                productQuery,
                MAX_PRODUCT_QUERY_LENGTH,
                "migration.history.error.product_query_too_long");
        if (dateFrom != null && dateTo != null && dateTo.isBefore(dateFrom)) {
            throw new IllegalArgumentException("migration.history.error.invalid_date_range");
        }
    }

    private static String normalize(String value, int maxLength, String errorKey) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String normalized = value.trim();
        if (normalized.length() > maxLength) {
            throw new IllegalArgumentException(errorKey);
        }
        return normalized;
    }
}
