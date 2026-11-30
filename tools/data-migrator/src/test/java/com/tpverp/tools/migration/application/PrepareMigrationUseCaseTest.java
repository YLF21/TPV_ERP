package com.tpverp.tools.migration.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tpverp.tools.migration.MigrationAnalysisReport;
import com.tpverp.tools.migration.backup.BackupManifest;
import com.tpverp.tools.migration.backup.PostgreSqlBackupService;
import com.tpverp.tools.migration.backup.PostBackupFailureException;
import com.tpverp.tools.migration.preflight.PreflightReport;
import com.tpverp.tools.migration.preflight.TargetInspection;
import com.tpverp.tools.migration.preflight.TargetSchemaContract;
import com.tpverp.tools.migration.safety.MigrationSafetySession;
import com.tpverp.tools.migration.safety.MigrationSafetySessionFactory;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PrepareMigrationUseCaseTest {

    private static final Path SOURCE = Path.of("source.dat");
    private static final Path BACKUP_DIRECTORY = Path.of("backups");
    private static final UUID COMPANY_ID = UUID.fromString(
            "11111111-1111-1111-1111-111111111111");
    private static final UUID STORE_ID = UUID.fromString(
            "22222222-2222-2222-2222-222222222222");

    @Test
    void keepsTheExclusiveSessionUntilTheVerifiedBackupIsComplete() {
        var preflight = mock(PreflightMigrationUseCase.class);
        var sessions = mock(MigrationSafetySessionFactory.class);
        var session = mock(MigrationSafetySession.class);
        var backups = mock(PostgreSqlBackupService.class);
        var checked = acceptedPreflight();
        var manifest = manifest(checked.report());
        when(sessions.open()).thenReturn(session);
        when(preflight.executeWithinSession(SOURCE, COMPANY_ID, STORE_ID, session))
                .thenReturn(checked);
        when(session.exportSnapshot()).thenReturn("snapshot");
        when(backups.create(
                SOURCE,
                BACKUP_DIRECTORY,
                checked.inspection().databaseBytes(),
                checked.inspection().serverVersionNumber(),
                "snapshot",
                checked.report())).thenReturn(manifest);
        var useCase = new PrepareMigrationUseCase(preflight, sessions, backups);

        var result = useCase.execute(SOURCE, COMPANY_ID, STORE_ID, BACKUP_DIRECTORY);

        assertThat(result.manifest()).isSameAs(manifest);
        var order = inOrder(sessions, preflight, session, backups);
        order.verify(sessions).open();
        order.verify(preflight).executeWithinSession(SOURCE, COMPANY_ID, STORE_ID, session);
        order.verify(session).exportSnapshot();
        order.verify(backups).create(
                SOURCE,
                BACKUP_DIRECTORY,
                checked.inspection().databaseBytes(),
                checked.inspection().serverVersionNumber(),
                "snapshot",
                checked.report());
        order.verify(session).close();
    }

    @Test
    void neverCreatesABackupWhenThePreflightIsRejected() {
        var preflight = mock(PreflightMigrationUseCase.class);
        var sessions = mock(MigrationSafetySessionFactory.class);
        var session = mock(MigrationSafetySession.class);
        var backups = mock(PostgreSqlBackupService.class);
        var rejected = rejectedPreflight();
        when(sessions.open()).thenReturn(session);
        when(preflight.executeWithinSession(SOURCE, COMPANY_ID, STORE_ID, session))
                .thenReturn(rejected);
        var useCase = new PrepareMigrationUseCase(preflight, sessions, backups);

        var result = useCase.execute(SOURCE, COMPANY_ID, STORE_ID, BACKUP_DIRECTORY);

        assertThat(result.targetRejected()).isTrue();
        verify(session, never()).exportSnapshot();
        verifyNoInteractions(backups);
        verify(session).close();
    }

    @Test
    void neverCreatesABackupWhenTheSourceIsBlocked() {
        var preflight = mock(PreflightMigrationUseCase.class);
        var sessions = mock(MigrationSafetySessionFactory.class);
        var session = mock(MigrationSafetySession.class);
        var backups = mock(PostgreSqlBackupService.class);
        var blocked = new PreflightMigrationUseCase.Result(source(), null, null);
        when(sessions.open()).thenReturn(session);
        when(preflight.executeWithinSession(SOURCE, COMPANY_ID, STORE_ID, session))
                .thenReturn(blocked);
        var useCase = new PrepareMigrationUseCase(preflight, sessions, backups);

        var result = useCase.execute(SOURCE, COMPANY_ID, STORE_ID, BACKUP_DIRECTORY);

        assertThat(result.sourceBlocked()).isTrue();
        verify(session, never()).exportSnapshot();
        verifyNoInteractions(backups);
        verify(session).close();
    }

    @Test
    void reportsManualInterventionWhenSessionCloseFailsAfterPublication() {
        var preflight = mock(PreflightMigrationUseCase.class);
        var sessions = mock(MigrationSafetySessionFactory.class);
        var session = mock(MigrationSafetySession.class);
        var backups = mock(PostgreSqlBackupService.class);
        var checked = acceptedPreflight();
        var manifest = manifest(checked.report());
        when(sessions.open()).thenReturn(session);
        when(preflight.executeWithinSession(SOURCE, COMPANY_ID, STORE_ID, session))
                .thenReturn(checked);
        when(session.exportSnapshot()).thenReturn("snapshot");
        when(backups.create(
                SOURCE,
                BACKUP_DIRECTORY,
                checked.inspection().databaseBytes(),
                checked.inspection().serverVersionNumber(),
                "snapshot",
                checked.report())).thenReturn(manifest);
        doThrow(new IllegalStateException("private close detail")).when(session).close();
        var useCase = new PrepareMigrationUseCase(preflight, sessions, backups);

        assertThatThrownBy(() -> useCase.execute(
                SOURCE, COMPANY_ID, STORE_ID, BACKUP_DIRECTORY))
                .isInstanceOf(PostBackupFailureException.class)
                .extracting(exception -> ((PostBackupFailureException) exception).manifest())
                .isSameAs(manifest);
    }

    private static PreflightMigrationUseCase.Result acceptedPreflight() {
        var inspection = inspection(0);
        var report = PreflightReport.from(source(), 165, inspection);
        return new PreflightMigrationUseCase.Result(source(), report, inspection);
    }

    private static PreflightMigrationUseCase.Result rejectedPreflight() {
        var inspection = inspection(1);
        var report = PreflightReport.from(source(), 165, inspection);
        return new PreflightMigrationUseCase.Result(source(), report, inspection);
    }

    private static TargetInspection inspection(long otherSessions) {
        var counts = new LinkedHashMap<String, Long>();
        TargetSchemaContract.operationalQueries().forEach(query -> counts.put(query.code(), 0L));
        return new TargetInspection(
                165,
                0,
                0,
                1,
                true,
                true,
                true,
                0,
                otherSessions,
                counts,
                1_024,
                180_003);
    }

    private static MigrationAnalysisReport source() {
        return new MigrationAnalysisReport(
                "Migración de datos",
                1,
                1,
                "A".repeat(64),
                "2026-08-20T00:00:00Z",
                Map.of(),
                1,
                1,
                0,
                0,
                0,
                0,
                List.of(),
                List.of());
    }

    private static BackupManifest manifest(PreflightReport preflight) {
        return new BackupManifest(
                1,
                "Migración de datos",
                "11112222333344445555666677778888",
                "2026-08-20T00:00:00Z",
                "PG_DUMP_CUSTOM",
                18,
                18,
                18,
                1_024,
                2_048,
                128,
                "A".repeat(64),
                "ARCHIVE_CATALOG_READABLE",
                false,
                preflight);
    }
}
