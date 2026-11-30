package com.tpverp.backend.migration.history;

import java.math.BigDecimal;

/** Counts all preserved representations; only eligible economic documents contribute to total. */
public record MigrationHistoryTotals(long documents, long countedDocuments,
        @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
        BigDecimal total) {}
