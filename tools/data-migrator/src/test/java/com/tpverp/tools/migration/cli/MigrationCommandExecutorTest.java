package com.tpverp.tools.migration.cli;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.tpverp.tools.migration.MigrationAnalysisReport;
import com.tpverp.tools.migration.application.AnalyzeBackupUseCase;
import com.tpverp.tools.migration.application.CreateMigrationResolutionUseCase;
import com.tpverp.tools.migration.application.PrepareMigrationUseCase;
import com.tpverp.tools.migration.application.PreflightMigrationUseCase;
import com.tpverp.tools.migration.application.SealMigrationResolutionUseCase;
import com.tpverp.tools.migration.backup.BackupException;
import com.tpverp.tools.migration.backup.BackupManifest;
import com.tpverp.tools.migration.preflight.PreflightReport;
import com.tpverp.tools.migration.report.SafeReportWriter;
import com.tpverp.tools.migration.resolution.MigrationResolutionTemplate;
import com.tpverp.tools.migration.resolution.SealedMigrationResolution;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class MigrationCommandExecutorTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void passesBothExplicitIdentifiersWithoutWritingThemToTheReport() throws Exception {
        UUID companyId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        var preflight = mock(PreflightMigrationUseCase.class);
        var report = new PreflightReport(
                "Migración de datos",
                "A".repeat(64),
                "2026-08-20T00:00:00Z",
                0,
                165,
                165,
                "APTO",
                List.of(),
                Map.of());
        when(preflight.execute(Path.of("source.dat"), companyId, storeId))
                .thenReturn(new PreflightMigrationUseCase.Result(source(), report));
        var executor = new MigrationCommandExecutor(
                mock(AnalyzeBackupUseCase.class),
                preflight,
                new SafeReportWriter(JsonMapper.builder().build()));
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = executor.execute(
                new String[]{
                        "comprobar", "source.dat",
                        "--empresa", companyId.toString(),
                        "--tienda", storeId.toString()
                },
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isZero();
        verify(preflight).execute(Path.of("source.dat"), companyId, storeId);
        assertThat(output.toString(StandardCharsets.UTF_8))
                .doesNotContain(companyId.toString(), storeId.toString());
        assertThat(error.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void writesOnlyTheSafeManifestAfterPreparation() {
        UUID companyId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        Path backupDirectory = Path.of("private-backup-directory");
        var prepare = mock(PrepareMigrationUseCase.class);
        var report = preflightReport();
        var manifest = manifest(report);
        when(prepare.execute(Path.of("source.dat"), companyId, storeId, backupDirectory))
                .thenReturn(new PrepareMigrationUseCase.Result(
                        new PreflightMigrationUseCase.Result(source(), report),
                        manifest));
        var executor = new MigrationCommandExecutor(
                mock(AnalyzeBackupUseCase.class),
                mock(PreflightMigrationUseCase.class),
                prepare,
                new SafeReportWriter(JsonMapper.builder().build()));
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = executor.execute(
                new String[]{
                        "preparar", "source.dat",
                        "--empresa", companyId.toString(),
                        "--tienda", storeId.toString(),
                        "--backup-dir", backupDirectory.toString()
                },
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isZero();
        verify(prepare).execute(Path.of("source.dat"), companyId, storeId, backupDirectory);
        assertThat(output.toString(StandardCharsets.UTF_8))
                .contains("ARCHIVE_CATALOG_READABLE")
                .doesNotContain(
                        companyId.toString(),
                        storeId.toString(),
                        backupDirectory.toString());
        assertThat(error.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void returnsExitCodeSixWithoutExposingBackupFailureDetails() {
        UUID companyId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        Path source = Path.of("private-source-name.dat");
        Path backupDirectory = Path.of("private-backup-directory");
        var prepare = mock(PrepareMigrationUseCase.class);
        when(prepare.execute(source, companyId, storeId, backupDirectory))
                .thenThrow(new BackupException("private technical detail"));
        var executor = new MigrationCommandExecutor(
                mock(AnalyzeBackupUseCase.class),
                mock(PreflightMigrationUseCase.class),
                prepare,
                new SafeReportWriter(JsonMapper.builder().build()));
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = executor.execute(
                new String[]{
                        "preparar", source.toString(),
                        "--empresa", companyId.toString(),
                        "--tienda", storeId.toString(),
                        "--backup-dir", backupDirectory.toString()
                },
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isEqualTo(6);
        assertThat(output.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(error.toString(StandardCharsets.UTF_8))
                .contains("backup de preparación")
                .doesNotContain(
                        "private technical detail",
                        source.toString(),
                        backupDirectory.toString(),
                        companyId.toString(),
                        storeId.toString());
    }

    @Test
    void rejectsAnInvalidReportDestinationBeforeStartingTheBackup() {
        UUID companyId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        var prepare = mock(PrepareMigrationUseCase.class);
        var executor = new MigrationCommandExecutor(
                mock(AnalyzeBackupUseCase.class),
                mock(PreflightMigrationUseCase.class),
                prepare,
                new SafeReportWriter(JsonMapper.builder().build()));
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = executor.execute(
                new String[]{
                        "preparar", "source.dat",
                        "--empresa", companyId.toString(),
                        "--tienda", storeId.toString(),
                        "--backup-dir", "private-backups",
                        "--output", "forbidden.dump"
                },
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isEqualTo(6);
        assertThat(output.toString(StandardCharsets.UTF_8)).isEmpty();
        verifyNoInteractions(prepare);
    }

    @Test
    void returnsExitElevenWhenTheReportFailsAfterBackupPublication() {
        UUID companyId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        Path source = Path.of("source.dat");
        Path backupDirectory = Path.of("private-backups");
        var prepare = mock(PrepareMigrationUseCase.class);
        var report = preflightReport();
        var manifest = manifest(report);
        when(prepare.execute(source, companyId, storeId, backupDirectory))
                .thenReturn(new PrepareMigrationUseCase.Result(
                        new PreflightMigrationUseCase.Result(source(), report), manifest));
        var executor = new MigrationCommandExecutor(
                mock(AnalyzeBackupUseCase.class),
                mock(PreflightMigrationUseCase.class),
                prepare,
                new SafeReportWriter(JsonMapper.builder().build()));
        var error = new ByteArrayOutputStream();
        var brokenOutput = new PrintStream(new OutputStream() {
            @Override
            public void write(int value) throws IOException {
                throw new IOException("private output detail");
            }
        });

        int exitCode = executor.execute(
                new String[]{
                        "preparar", source.toString(),
                        "--empresa", companyId.toString(),
                        "--tienda", storeId.toString(),
                        "--backup-dir", backupDirectory.toString()
                },
                brokenOutput,
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isEqualTo(11);
        assertThat(error.toString(StandardCharsets.UTF_8))
                .contains("No vuelva a ejecutarla", "intervención técnica")
                .doesNotContain("private output detail");
    }

    @Test
    void aReportCollisionAfterPrevalidationReturnsElevenWithoutOverwritingIt()
            throws Exception {
        UUID companyId = UUID.randomUUID();
        UUID storeId = UUID.randomUUID();
        Path source = temporaryDirectory.resolve("source.dat");
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("backups"));
        Path reportDestination = temporaryDirectory.resolve("report.json");
        Files.writeString(source, "source");
        var prepare = mock(PrepareMigrationUseCase.class);
        var report = preflightReport();
        var manifest = manifest(report);
        when(prepare.execute(source, companyId, storeId, backupDirectory)).thenAnswer(invocation -> {
            Files.writeString(reportDestination, "racer");
            return new PrepareMigrationUseCase.Result(
                    new PreflightMigrationUseCase.Result(source(), report), manifest);
        });
        var executor = new MigrationCommandExecutor(
                mock(AnalyzeBackupUseCase.class),
                mock(PreflightMigrationUseCase.class),
                prepare,
                new SafeReportWriter(JsonMapper.builder().build()));
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = executor.execute(
                new String[]{
                        "preparar", source.toString(),
                        "--empresa", companyId.toString(),
                        "--tienda", storeId.toString(),
                        "--backup-dir", backupDirectory.toString(),
                        "--output", reportDestination.toString()
                },
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isEqualTo(11);
        assertThat(Files.readString(reportDestination)).isEqualTo("racer");
        assertThat(output.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(error.toString(StandardCharsets.UTF_8))
                .contains("No vuelva a ejecutarla")
                .doesNotContain(reportDestination.toString());
    }

    @Test
    void createsSensitiveResolutionOnlyInTheExplicitFile() throws Exception {
        Path source = temporaryDirectory.resolve("source.dat");
        Path destination = temporaryDirectory.resolve("template.json");
        var create = mock(CreateMigrationResolutionUseCase.class);
        var template = sensitiveTemplate();
        when(create.execute(source)).thenReturn(template);
        var executor = new MigrationCommandExecutor(
                mock(AnalyzeBackupUseCase.class),
                mock(PreflightMigrationUseCase.class),
                mock(PrepareMigrationUseCase.class),
                new SafeReportWriter(JsonMapper.builder().build()),
                create,
                mock(SealMigrationResolutionUseCase.class));
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = executor.execute(
                new String[]{
                        "crear-resolucion", source.toString(),
                        "--output", destination.toString()
                },
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isZero();
        verify(create).execute(source);
        assertThat(Files.readString(destination)).contains("PRIVATE CUSTOMER");
        assertThat(output.toString(StandardCharsets.UTF_8))
                .isEqualTo("Informe creado." + System.lineSeparator())
                .doesNotContain("PRIVATE CUSTOMER", "PRIVATE-DOCUMENT");
        assertThat(error.toString(StandardCharsets.UTF_8)).isEmpty();
    }

    @Test
    void sealsResolutionWithoutExposingItsPayloadOrTechnicalFailures() throws Exception {
        Path source = temporaryDirectory.resolve("source.dat");
        Path templatePath = temporaryDirectory.resolve("template.json");
        Path destination = temporaryDirectory.resolve("sealed.json");
        Files.writeString(templatePath, "private template");
        var seal = mock(SealMigrationResolutionUseCase.class);
        var sealed = sealedResolution();
        when(seal.execute(source, templatePath)).thenReturn(sealed);
        var executor = new MigrationCommandExecutor(
                mock(AnalyzeBackupUseCase.class),
                mock(PreflightMigrationUseCase.class),
                mock(PrepareMigrationUseCase.class),
                new SafeReportWriter(JsonMapper.builder().build()),
                mock(CreateMigrationResolutionUseCase.class),
                seal);
        var output = new ByteArrayOutputStream();
        var error = new ByteArrayOutputStream();

        int exitCode = executor.execute(
                new String[]{
                        "sellar-resolucion", source.toString(),
                        "--resolucion", templatePath.toString(),
                        "--output", destination.toString()
                },
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(exitCode).isZero();
        assertThat(Files.readString(destination))
                .contains("PRIVATE CUSTOMER", "hmacSha256");
        assertThat(output.toString(StandardCharsets.UTF_8))
                .doesNotContain("PRIVATE CUSTOMER", "PRIVATE-DOCUMENT");
        assertThat(error.toString(StandardCharsets.UTF_8)).isEmpty();

        Path rejectedDestination = temporaryDirectory.resolve("rejected.json");
        when(seal.execute(source, templatePath))
                .thenThrow(new IllegalArgumentException("PRIVATE TECHNICAL DETAIL"));
        output.reset();
        error.reset();
        int rejected = executor.execute(
                new String[]{
                        "sellar-resolucion", source.toString(),
                        "--resolucion", templatePath.toString(),
                        "--output", rejectedDestination.toString()
                },
                new PrintStream(output, true, StandardCharsets.UTF_8),
                new PrintStream(error, true, StandardCharsets.UTF_8));

        assertThat(rejected).isEqualTo(8);
        assertThat(rejectedDestination).doesNotExist();
        assertThat(output.toString(StandardCharsets.UTF_8)).isEmpty();
        assertThat(error.toString(StandardCharsets.UTF_8))
                .contains("No se pudo completar la migración de datos")
                .doesNotContain("PRIVATE TECHNICAL DETAIL");
    }

    private static PreflightReport preflightReport() {
        return new PreflightReport(
                "Migración de datos",
                "A".repeat(64),
                "2026-08-20T00:00:00Z",
                0,
                165,
                165,
                "APTO",
                List.of(),
                Map.of());
    }

    private static BackupManifest manifest(PreflightReport report) {
        return new BackupManifest(
                1,
                "Migración de datos",
                "11112222333344445555666677778888",
                "2026-08-20T00:00:00Z",
                "PG_DUMP_CUSTOM",
                18,
                18,
                18,
                1,
                2,
                1,
                "A".repeat(64),
                "ARCHIVE_CATALOG_READABLE",
                false,
                report);
    }

    private static MigrationResolutionTemplate sensitiveTemplate() {
        return new MigrationResolutionTemplate(
                MigrationResolutionTemplate.FORMAT,
                "A".repeat(64),
                "2026-08-20T00:00:00Z",
                true,
                List.of(new MigrationResolutionTemplate.PartyConflict(
                        "TOKEN", MigrationResolutionTemplate.PartyKind.CUSTOMER,
                        "1", "PRIVATE CUSTOMER", "PRIVATE-DOCUMENT",
                        "NIF", "RESOLVED-DOCUMENT")),
                List.of(),
                List.of());
    }

    private static SealedMigrationResolution sealedResolution() {
        return new SealedMigrationResolution(
                SealedMigrationResolution.FORMAT,
                "A".repeat(64),
                "2026-08-20T00:00:01Z",
                true,
                sensitiveTemplate(),
                "B".repeat(64));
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
}
