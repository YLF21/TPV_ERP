package com.tpverp.tools.migration.preflight;

import com.tpverp.tools.migration.MigrationAnalysisReport;
import com.tpverp.tools.migration.ConservativeMigrationPolicyReport;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

public record PreflightReport(
        String sourceLabel,
        String sourceSha256,
        String analyzedAt,
        long sourceRows,
        int expectedSchemaVersion,
        Integer actualSchemaVersion,
        String result,
        List<Check> checks,
        Map<String, Long> operationalCounts,
        ConservativeMigrationPolicyReport sourcePolicy) {

    public PreflightReport {
        checks = List.copyOf(checks);
        operationalCounts = Collections.unmodifiableMap(new LinkedHashMap<>(operationalCounts));
        if (sourcePolicy == null) {
            throw new IllegalArgumentException("SOURCE_POLICY_REQUIRED");
        }
    }

    public PreflightReport(
            String sourceLabel,
            String sourceSha256,
            String analyzedAt,
            long sourceRows,
            int expectedSchemaVersion,
            Integer actualSchemaVersion,
            String result,
            List<Check> checks,
            Map<String, Long> operationalCounts) {
        this(sourceLabel, sourceSha256, analyzedAt, sourceRows, expectedSchemaVersion,
                actualSchemaVersion, result, checks, operationalCounts,
                ConservativeMigrationPolicyReport.acceptedEmpty());
    }

    public static PreflightReport from(
            MigrationAnalysisReport source,
            int expectedSchemaVersion,
            TargetInspection target) {
        return from(source, expectedSchemaVersion, target,
                ConservativeMigrationPolicyReport.acceptedEmpty());
    }

    public static PreflightReport from(
            MigrationAnalysisReport source,
            int expectedSchemaVersion,
            TargetInspection target,
            ConservativeMigrationPolicyReport sourcePolicy) {
        boolean accepted = target.accepted(expectedSchemaVersion) && sourcePolicy.accepted();
        return new PreflightReport(
                source.sourceLabel(),
                source.sha256(),
                source.analyzedAt(),
                source.totalRows(),
                expectedSchemaVersion,
                target.actualSchemaVersion(),
                accepted ? "APTO" : "RECHAZADO",
                List.of(
                        new Check(
                                "SOURCE_STRUCTURE",
                                source.blockingMalformedRows() == 0,
                                source.blockingMalformedRows()),
                        new Check(
                                "SOURCE_POLICY",
                                sourcePolicy.accepted(),
                                sourcePolicy.blockingRows()),
                        new Check(
                                "FLYWAY_VERSION",
                                target.actualSchemaVersion() != null
                                        && target.actualSchemaVersion() == expectedSchemaVersion,
                                target.actualSchemaVersion()),
                        new Check(
                                "FLYWAY_SUCCESS",
                                target.failedFlywayMigrations() == 0,
                                known(target.failedFlywayMigrations())),
                        new Check(
                                "REQUIRED_OBJECTS",
                                target.missingRequiredObjects() == 0,
                                target.missingRequiredObjects()),
                        new Check(
                                "SINGLE_INSTALLATION",
                                target.installations() == 1,
                                known(target.installations())),
                        new Check("STORE_EXISTS", target.storeExists(), null),
                        new Check("STORE_CURRENCY_EUR", target.euroStore(), null),
                        new Check("READ_ONLY_TRANSACTION", target.readOnlyTransaction(), null),
                        new Check(
                                "NO_ACTIVE_ERP_SESSIONS",
                                target.activeErpSessions() == 0,
                                known(target.activeErpSessions())),
                        new Check(
                                "NO_OTHER_CLIENT_SESSIONS",
                                target.otherClientSessions() == 0,
                                target.otherClientSessions()),
                        new Check(
                                "NO_PREVIOUS_MIGRATIONS",
                                migrationCount(target.operationalCounts()) == 0,
                                known(migrationCount(target.operationalCounts()))),
                        new Check(
                                "NO_OPERATIONAL_DATA",
                                operationalDataEmpty(target.operationalCounts()),
                                operationalTotal(target.operationalCounts()))),
                target.operationalCounts(),
                sourcePolicy);
    }

    public boolean accepted() {
        return "APTO".equals(result);
    }

    public record Check(String code, boolean passed, Number observed) {
    }

    private static Number known(long value) {
        return value < 0 ? null : value;
    }

    private static Number operationalTotal(Map<String, Long> counts) {
        var values = counts.entrySet().stream()
                .filter(entry -> !"MIGRACIONES".equals(entry.getKey()))
                .map(Map.Entry::getValue)
                .toList();
        if (values.stream().anyMatch(value -> value < 0)) {
            return null;
        }
        return values.stream().mapToLong(Long::longValue).sum();
    }

    private static boolean operationalDataEmpty(Map<String, Long> counts) {
        return counts.entrySet().stream()
                .filter(entry -> !"MIGRACIONES".equals(entry.getKey()))
                .allMatch(entry -> entry.getValue() == 0);
    }

    private static long migrationCount(Map<String, Long> counts) {
        return counts.getOrDefault("MIGRACIONES", -1L);
    }
}
