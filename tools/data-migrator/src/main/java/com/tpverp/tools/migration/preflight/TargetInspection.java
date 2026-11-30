package com.tpverp.tools.migration.preflight;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

public record TargetInspection(
        Integer actualSchemaVersion,
        long failedFlywayMigrations,
        long missingRequiredObjects,
        long installations,
        boolean storeExists,
        boolean euroStore,
        boolean readOnlyTransaction,
        long activeErpSessions,
        long otherClientSessions,
        Map<String, Long> operationalCounts,
        long databaseBytes,
        int serverVersionNumber) {

    public TargetInspection(
            Integer actualSchemaVersion,
            long failedFlywayMigrations,
            long missingRequiredObjects,
            long installations,
            boolean storeExists,
            boolean euroStore,
            boolean readOnlyTransaction,
            long activeErpSessions,
            long otherClientSessions,
            Map<String, Long> operationalCounts) {
        this(
                actualSchemaVersion,
                failedFlywayMigrations,
                missingRequiredObjects,
                installations,
                storeExists,
                euroStore,
                readOnlyTransaction,
                activeErpSessions,
                otherClientSessions,
                operationalCounts,
                -1,
                -1);
    }

    public TargetInspection(
            Integer actualSchemaVersion,
            long failedFlywayMigrations,
            long missingRequiredObjects,
            long installations,
            boolean storeExists,
            boolean euroStore,
            boolean readOnlyTransaction,
            long activeErpSessions,
            long otherClientSessions,
            Map<String, Long> operationalCounts,
            long databaseBytes) {
        this(
                actualSchemaVersion,
                failedFlywayMigrations,
                missingRequiredObjects,
                installations,
                storeExists,
                euroStore,
                readOnlyTransaction,
                activeErpSessions,
                otherClientSessions,
                operationalCounts,
                databaseBytes,
                -1);
    }

    public TargetInspection {
        operationalCounts = Collections.unmodifiableMap(new LinkedHashMap<>(operationalCounts));
    }

    public boolean accepted(int expectedSchemaVersion) {
        return actualSchemaVersion != null
                && actualSchemaVersion == expectedSchemaVersion
                && failedFlywayMigrations == 0
                && missingRequiredObjects == 0
                && installations == 1
                && storeExists
                && euroStore
                && readOnlyTransaction
                && activeErpSessions == 0
                && otherClientSessions == 0
                && operationalCounts.values().stream().allMatch(value -> value == 0);
    }
}
