package com.tpverp.tools.migration;

import java.util.List;
import java.util.LinkedHashMap;
import java.util.Map;

public record MigrationAnalysisReport(
        String sourceLabel,
        long compressedBytes,
        long uncompressedBytes,
        String sha256,
        String analyzedAt,
        Map<String, String> metadata,
        int archiveEntries,
        int dataTables,
        int nonEmptyTables,
        long totalRows,
        long malformedRows,
        long blockingMalformedRows,
        List<String> warnings,
        List<MigrationTableAnalysis> tables) {

    public MigrationAnalysisReport {
        metadata = java.util.Collections.unmodifiableMap(new LinkedHashMap<>(metadata));
        warnings = List.copyOf(warnings);
        tables = List.copyOf(tables);
    }
}
