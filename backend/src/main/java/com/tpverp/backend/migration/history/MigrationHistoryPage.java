package com.tpverp.backend.migration.history;

import java.util.List;

public record MigrationHistoryPage(
        List<MigrationHistoryDocumentSummary> items,
        int page,
        int size,
        long totalElements,
        int totalPages) {

    public MigrationHistoryPage {
        items = List.copyOf(items);
    }
}
