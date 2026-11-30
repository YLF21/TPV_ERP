package com.tpverp.tools.migration.application;

import com.tpverp.tools.migration.MigrationAnalysisReport;
import com.tpverp.tools.migration.ConservativeMigrationPolicyAnalyzer;
import com.tpverp.tools.migration.ConservativeMigrationPolicyReport;
import com.tpverp.tools.migration.config.MigrationProperties;
import com.tpverp.tools.migration.postgres.TargetDatabaseInspector;
import com.tpverp.tools.migration.preflight.PreflightReport;
import com.tpverp.tools.migration.preflight.TargetInspection;
import com.tpverp.tools.migration.safety.MigrationSafetySession;
import com.tpverp.tools.migration.safety.MigrationSafetySessionFactory;
import java.nio.file.Path;
import java.util.UUID;

public final class PreflightMigrationUseCase {

    private final AnalyzeBackupUseCase analyze;
    private final TargetDatabaseInspector inspector;
    private final MigrationProperties properties;
    private final MigrationSafetySessionFactory sessions;
    private final ConservativeMigrationPolicyAnalyzer policyAnalyzer;

    public PreflightMigrationUseCase(
            AnalyzeBackupUseCase analyze,
            TargetDatabaseInspector inspector,
            MigrationProperties properties,
            MigrationSafetySessionFactory sessions,
            ConservativeMigrationPolicyAnalyzer policyAnalyzer) {
        this.analyze = analyze;
        this.inspector = inspector;
        this.properties = properties;
        this.sessions = sessions;
        this.policyAnalyzer = policyAnalyzer;
    }

    public Result execute(Path sourcePath, UUID companyId, UUID storeId) {
        MigrationAnalysisReport source = analyze.execute(sourcePath);
        if (source.blockingMalformedRows() > 0) {
            return new Result(source, null, null);
        }
        try (var session = sessions.open()) {
            return inspectWithinSession(sourcePath, source, companyId, storeId, session);
        }
    }

    Result executeWithinSession(
            Path sourcePath,
            UUID companyId,
            UUID storeId,
            MigrationSafetySession session) {
        MigrationAnalysisReport source = analyze.execute(sourcePath);
        if (source.blockingMalformedRows() > 0) {
            return new Result(source, null, null);
        }
        return inspectWithinSession(sourcePath, source, companyId, storeId, session);
    }

    private Result inspectWithinSession(
            Path sourcePath,
            MigrationAnalysisReport source,
            UUID companyId,
            UUID storeId,
            MigrationSafetySession session) {
        TargetInspection target = inspector.inspect(
                session.connection(),
                companyId,
                storeId,
                properties.getExpectedSchemaVersion());
        ConservativeMigrationPolicyReport sourcePolicy = policyAnalyzer.analyze(sourcePath);
        return new Result(
                source,
                PreflightReport.from(
                        source,
                        properties.getExpectedSchemaVersion(),
                        target,
                        sourcePolicy),
                target);
    }

    public record Result(
            MigrationAnalysisReport source,
            PreflightReport report,
            TargetInspection inspection) {

        public Result(MigrationAnalysisReport source, PreflightReport report) {
            this(source, report, null);
        }

        public boolean sourceBlocked() {
            return report == null;
        }
    }
}
