package com.tpverp.tools.migration;

import java.util.Map;

public record MigrationTableAnalysis(
        String table,
        long bytes,
        int expectedColumns,
        long rows,
        long malformedRows,
        long reconstructedRows,
        boolean excludedFromMigration,
        Map<Integer, Long> observedColumnCounts) {

    public MigrationTableAnalysis {
        observedColumnCounts = Map.copyOf(observedColumnCounts);
    }
}
