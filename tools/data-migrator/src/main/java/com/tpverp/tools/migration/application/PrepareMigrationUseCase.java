package com.tpverp.tools.migration.application;

import com.tpverp.tools.migration.backup.BackupManifest;
import com.tpverp.tools.migration.backup.PostBackupFailureException;
import com.tpverp.tools.migration.backup.PostgreSqlBackupService;
import com.tpverp.tools.migration.safety.MigrationSafetySessionFactory;
import java.nio.file.Path;
import java.util.UUID;

public final class PrepareMigrationUseCase {

    private final PreflightMigrationUseCase preflight;
    private final MigrationSafetySessionFactory sessions;
    private final PostgreSqlBackupService backups;

    public PrepareMigrationUseCase(
            PreflightMigrationUseCase preflight,
            MigrationSafetySessionFactory sessions,
            PostgreSqlBackupService backups) {
        this.preflight = preflight;
        this.sessions = sessions;
        this.backups = backups;
    }

    public Result execute(
            Path source,
            UUID companyId,
            UUID storeId,
            Path backupDirectory) {
        BackupManifest publishedManifest = null;
        try (var session = sessions.open()) {
            var checked = preflight.executeWithinSession(source, companyId, storeId, session);
            if (checked.sourceBlocked() || !checked.report().accepted()) {
                return new Result(checked, null);
            }
            String snapshot = session.exportSnapshot();
            publishedManifest = backups.create(
                    source,
                    backupDirectory,
                    checked.inspection().databaseBytes(),
                    checked.inspection().serverVersionNumber(),
                    snapshot,
                    checked.report());
            return new Result(checked, publishedManifest);
        } catch (PostBackupFailureException exception) {
            throw exception;
        } catch (Exception exception) {
            if (publishedManifest != null) {
                throw new PostBackupFailureException(publishedManifest, exception);
            }
            if (exception instanceof RuntimeException runtimeException) {
                throw runtimeException;
            }
            throw new IllegalStateException("No se pudo cerrar la preparación", exception);
        }
    }

    public record Result(
            PreflightMigrationUseCase.Result preflight,
            BackupManifest manifest) {

        public boolean sourceBlocked() {
            return preflight.sourceBlocked();
        }

        public boolean targetRejected() {
            return !sourceBlocked() && !preflight.report().accepted();
        }
    }
}
