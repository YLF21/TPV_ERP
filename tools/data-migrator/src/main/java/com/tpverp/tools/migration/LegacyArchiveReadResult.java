package com.tpverp.tools.migration;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

record LegacyArchiveReadResult(
        LegacyBackupSchema schema,
        Map<String, Long> rowsByTable,
        Map<String, Long> reconstructedRowsByTable,
        Map<String, Long> entryBytesByTable,
        int archiveEntries,
        long uncompressedBytes) {

    LegacyArchiveReadResult {
        rowsByTable = Collections.unmodifiableMap(new LinkedHashMap<>(rowsByTable));
        reconstructedRowsByTable = Collections.unmodifiableMap(
                new LinkedHashMap<>(reconstructedRowsByTable));
        entryBytesByTable = Map.copyOf(entryBytesByTable);
    }
}
