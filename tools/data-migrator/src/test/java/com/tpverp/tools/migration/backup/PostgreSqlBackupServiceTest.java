package com.tpverp.tools.migration.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tpverp.tools.migration.backup.ExternalCommandRunner.CommandRequest;
import com.tpverp.tools.migration.backup.ExternalCommandRunner.CommandResult;
import com.tpverp.tools.migration.backup.ExternalCommandRunner.OutputMode;
import com.tpverp.tools.migration.config.MigrationProperties;
import com.tpverp.tools.migration.preflight.PreflightReport;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class PostgreSqlBackupServiceTest {

    private static final String BACKUP_TOKEN = "11112222333344445555666677778888";
    private static final int SERVER_VERSION_NUMBER = 180_003;
    private static final byte[] ARCHIVE = "PGDMP-test-archive".getBytes(StandardCharsets.UTF_8);

    @TempDir
    Path temporaryDirectory;

    private Path dumpExecutable;
    private Path restoreExecutable;

    @BeforeEach
    void createExecutableFixtures() throws IOException {
        dumpExecutable = Files.createFile(temporaryDirectory.resolve("pg_dump.exe"));
        restoreExecutable = Files.createFile(temporaryDirectory.resolve("pg_restore.exe"));
    }

    @Test
    void streamsAndPublishesACustomBackupWithoutLeakingSecrets() throws Exception {
        Path source = source();
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("technical-backups"));
        var runner = new FakeRunner();
        var service = service(runner);

        BackupManifest manifest = service.create(
                source,
                backupDirectory,
                1_024,
                SERVER_VERSION_NUMBER,
                "safe-snapshot",
                preflight());

        assertThat(runner.invocations).hasSize(4);
        assertThat(runner.invocations.get(0).command()).containsExactly(
                dumpExecutable.toRealPath().toString(), "--version");
        assertThat(runner.invocations.get(1).command()).containsExactly(
                restoreExecutable.toRealPath().toString(), "--version");
        CommandRequest dump = runner.invocations.get(2);
        assertThat(dump.command())
                .contains(
                        "--format=custom",
                        "--no-password",
                        "--snapshot=safe-snapshot",
                        "--dbname=postgresql://localhost:5432/private_database?sslmode=require",
                        "--username=technical-user")
                .noneMatch(argument -> argument.startsWith("--file="))
                .noneMatch(argument -> argument.contains(" private-password "));
        assertThat(dump.outputMode()).isEqualTo(OutputMode.STREAM);
        assertThat(dump.maximumOutputBytes())
                .isEqualTo(PostgreSqlBackupService.maximumDumpBytes(1_024));
        assertThat(dump.environment())
                .containsExactly(Map.entry("PGPASSWORD", " private-password "));
        CommandRequest restore = runner.invocations.get(3);
        assertThat(restore.command()).contains("--list");
        assertThat(restore.outputMode()).isEqualTo(OutputMode.DISCARD);
        assertThat(restore.environment()).isEmpty();

        assertThat(manifest.backupToken())
                .isEqualTo(BACKUP_TOKEN)
                .matches("[0-9a-f]{32}")
                .doesNotContain("-");
        assertThat(manifest.serverMajorVersion()).isEqualTo(18);
        assertThat(manifest.pgDumpMajorVersion()).isEqualTo(18);
        assertThat(manifest.pgRestoreMajorVersion()).isEqualTo(18);
        assertThat(manifest.format()).isEqualTo("PG_DUMP_CUSTOM");
        assertThat(manifest.archiveValidation()).isEqualTo("ARCHIVE_CATALOG_READABLE");
        assertThat(manifest.automaticRestorePerformed()).isFalse();
        assertThat(manifest.backupBytes()).isEqualTo(ARCHIVE.length);
        assertThat(manifest.backupSha256()).matches("[0-9A-F]{64}");

        Path finalBackup = backupDirectory.resolve("migracion-datos-" + BACKUP_TOKEN + ".dump");
        assertThat(Files.readAllBytes(finalBackup)).isEqualTo(ARCHIVE);
        assertThat(backupDirectory).isDirectoryContaining(path ->
                path.getFileName().toString().equals(finalBackup.getFileName().toString()));
        assertThat(backupDirectory).isDirectoryNotContaining(path ->
                path.getFileName().toString().endsWith(".partial"));

        var mapper = JsonMapper.builder().build();
        String json = mapper.writeValueAsString(manifest);
        @SuppressWarnings("unchecked")
        Map<String, Object> serialized = mapper.readValue(json, Map.class);
        assertThat(serialized.keySet()).containsExactlyInAnyOrder(
                "manifestVersion",
                "operationLabel",
                "backupToken",
                "createdAt",
                "format",
                "serverMajorVersion",
                "pgDumpMajorVersion",
                "pgRestoreMajorVersion",
                "databaseBytes",
                "requiredFreeBytes",
                "backupBytes",
                "backupSha256",
                "archiveValidation",
                "automaticRestorePerformed",
                "preflight");
        assertThat(serialized)
                .containsEntry("backupToken", BACKUP_TOKEN)
                .containsEntry("archiveValidation", "ARCHIVE_CATALOG_READABLE")
                .containsEntry("automaticRestorePerformed", false);
        assertThat(json)
                .contains("\"backupToken\":\"" + BACKUP_TOKEN + "\"")
                .doesNotContain(
                        source.toString(),
                        source.getFileName().toString(),
                        backupDirectory.toString(),
                        " private-password ",
                        "technical-user",
                        "jdbc:postgresql",
                        "safe-snapshot");
    }

    @Test
    void stagingCollisionNeverDeletesFilesOwnedByAnotherOperation() throws Exception {
        Path source = source();
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("staging-collision"));
        Path partial = backupDirectory.resolve(".migracion-datos-" + BACKUP_TOKEN + ".dump.partial");
        Path anchor = partial.resolveSibling(partial.getFileName() + ".identity");
        Files.writeString(partial, "foreign partial");
        Files.writeString(anchor, "foreign anchor");
        var runner = new FakeRunner();

        assertThatThrownBy(() -> service(runner).create(
                source, backupDirectory, 1_024, SERVER_VERSION_NUMBER, "snapshot", preflight()))
                .isInstanceOf(BackupException.class);

        assertThat(Files.readString(partial)).isEqualTo("foreign partial");
        assertThat(Files.readString(anchor)).isEqualTo("foreign anchor");
        assertThat(runner.invocations).hasSize(2);
    }

    @Test
    void anchorCollisionNeverDeletesAnExistingIdentityFile() throws Exception {
        Path source = source();
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("anchor-collision"));
        Path partial = backupDirectory.resolve(".migracion-datos-" + BACKUP_TOKEN + ".dump.partial");
        Path anchor = partial.resolveSibling(partial.getFileName() + ".identity");
        Files.writeString(anchor, "foreign anchor");
        var runner = new FakeRunner();

        assertThatThrownBy(() -> service(runner).create(
                source, backupDirectory, 1_024, SERVER_VERSION_NUMBER, "snapshot", preflight()))
                .isInstanceOf(BackupException.class);

        assertThat(Files.readString(anchor)).isEqualTo("foreign anchor");
        assertThat(runner.invocations).hasSize(2);
        assertThat(backupDirectory.resolve("migracion-datos-" + BACKUP_TOKEN + ".dump")).doesNotExist();
    }

    @Test
    void aPublicationRaceNeverOverwritesTheCompetingDestination() throws Exception {
        Path source = source();
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("collision"));
        Path finalBackup = backupDirectory.resolve("migracion-datos-" + BACKUP_TOKEN + ".dump");
        BackupPublisher racingPublisher = (staging, destination) -> {
            Files.writeString(destination, "racer");
            Files.createLink(destination, staging);
        };

        assertThatThrownBy(() -> service(new FakeRunner(), racingPublisher).create(
                source,
                backupDirectory,
                1_024,
                SERVER_VERSION_NUMBER,
                "safe-snapshot",
                preflight())).isInstanceOf(BackupException.class)
                .isNotInstanceOf(PostBackupFailureException.class);

        assertThat(Files.readString(finalBackup)).isEqualTo("racer");
        assertThat(backupDirectory).isDirectoryNotContaining(path ->
                path.getFileName().toString().endsWith(".partial"));
    }

    @Test
    void detectsAStagingIdentitySwapAndNeverDeletesTheForeignFile() throws Exception {
        Path source = source();
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("identity"));
        Path partial = backupDirectory.resolve(".migracion-datos-" + BACKUP_TOKEN + ".dump.partial");
        Path published = backupDirectory.resolve("migracion-datos-" + BACKUP_TOKEN + ".dump");
        BackupPublisher swappingPublisher = (staging, destination) -> {
            Files.createLink(destination, staging);
            try {
                Files.delete(staging);
                Files.writeString(staging, "foreign");
            } catch (IOException exception) {
                Assumptions.abort("El sistema no permite simular el intercambio de identidad");
            }
        };

        assertThatThrownBy(() -> service(new FakeRunner(), swappingPublisher).create(
                source,
                backupDirectory,
                1_024,
                SERVER_VERSION_NUMBER,
                "safe-snapshot",
                preflight())).isInstanceOf(PostBackupFailureException.class);

        assertThat(Files.readAllBytes(published)).isEqualTo(ARCHIVE);
        assertThat(Files.readString(partial)).isEqualTo("foreign");
    }

    @Test
    void rejectsEncodedOrUnknownJdbcParametersBeforeAnyCommand() throws Exception {
        Path source = source();
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("encoded-secret"));
        var runner = new FakeRunner();
        MigrationProperties properties = properties();
        properties.getDatabase().setUrl(
                "jdbc:postgresql://localhost:5432/private_database?pass%77ord=encoded-secret");
        var service = service(properties, runner, BackupPublisher.hardLinkCreateNew());

        assertThatThrownBy(() -> service.create(
                source,
                backupDirectory,
                1_024,
                SERVER_VERSION_NUMBER,
                "safe-snapshot",
                preflight())).isInstanceOf(BackupException.class);

        assertThat(runner.invocations).isEmpty();
        assertThat(runner.invocations.stream().flatMap(request -> request.command().stream()))
                .noneMatch(argument -> argument.contains("encoded-secret"));
        assertThat(backupDirectory).isEmptyDirectory();
    }

    @Test
    void validatesAbsoluteRealExecutablesAndExactServerMajorBeforeStaging() throws Exception {
        Path source = source();
        Path relativeDirectory = Files.createDirectory(temporaryDirectory.resolve("relative-tool"));
        MigrationProperties relative = properties();
        relative.setPgDumpCommand("pg_dump.exe");
        var noCommands = new FakeRunner();

        assertThatThrownBy(() -> service(relative, noCommands, BackupPublisher.hardLinkCreateNew())
                .create(source, relativeDirectory, 1_024, SERVER_VERSION_NUMBER, "snapshot", preflight()))
                .isInstanceOf(BackupException.class);
        assertThat(noCommands.invocations).isEmpty();

        Path scriptDirectory = Files.createDirectory(temporaryDirectory.resolve("script-tool"));
        Path script = Files.createFile(temporaryDirectory.resolve("pg_dump.cmd"));
        MigrationProperties scripted = properties();
        scripted.setPgDumpCommand(script.toString());
        assertThatThrownBy(() -> service(scripted, noCommands, BackupPublisher.hardLinkCreateNew())
                .create(source, scriptDirectory, 1_024, SERVER_VERSION_NUMBER, "snapshot", preflight()))
                .isInstanceOf(BackupException.class);
        assertThat(noCommands.invocations).isEmpty();

        Path versionDirectory = Files.createDirectory(temporaryDirectory.resolve("version-mismatch"));
        var wrongVersion = new FakeRunner();
        wrongVersion.dumpVersion = "pg_dump (PostgreSQL) 17.9";
        assertThatThrownBy(() -> service(wrongVersion).create(
                source,
                versionDirectory,
                1_024,
                SERVER_VERSION_NUMBER,
                "snapshot",
                preflight())).isInstanceOf(BackupException.class);
        assertThat(wrongVersion.invocations).hasSize(2);
        assertThat(versionDirectory).isEmptyDirectory();
    }

    @Test void identifiesMissingWindowsDependenciesBeforeStagingOrDumpWithoutWeakeningEnvironment() throws Exception {
        for (boolean dump : List.of(true, false)) {
            Path directory=Files.createDirectory(temporaryDirectory.resolve(dump ? "missing-dump-dll" : "missing-restore-dll"));
            var runner=new FakeRunner();
            if(dump) runner.dumpVersionExitCode=(int)0xC0000135L;
            else runner.restoreVersionExitCode=(int)0xC0000135L;
            assertThatThrownBy(() -> service(runner).create(source(),directory,1024,SERVER_VERSION_NUMBER,"snapshot",preflight()))
                    .isInstanceOfSatisfying(BackupException.class, failure -> assertThat(failure.code()).isEqualTo(
                            dump ? "BACKUP_PG_DUMP_DEPENDENCY_MISSING" : "BACKUP_PG_RESTORE_DEPENDENCY_MISSING"));
            assertThat(runner.invocations).hasSize(dump ? 1 : 2);
            assertThat(runner.invocations).allSatisfy(request -> {
                assertThat(request.command()).contains("--version");
                assertThat(request.environment()).isEmpty();
            });
            assertThat(directory).isEmptyDirectory();
        }
    }

    @Test void providesStageCodesForDirectoryExecutableAndVersionFailures() throws Exception {
        var runner=new FakeRunner();
        assertThatThrownBy(() -> service(runner).create(source(),temporaryDirectory.resolve("missing"),1024,SERVER_VERSION_NUMBER,"snapshot",preflight()))
                .isInstanceOfSatisfying(BackupException.class,error -> assertThat(error.code()).isEqualTo("BACKUP_DIRECTORY_INVALID"));
        var config=properties(); config.setPgDumpCommand("pg_dump.exe");
        Path directory=Files.createDirectory(temporaryDirectory.resolve("stages"));
        assertThatThrownBy(() -> service(config,runner,BackupPublisher.hardLinkCreateNew()).create(source(),directory,1024,SERVER_VERSION_NUMBER,"snapshot",preflight()))
                .isInstanceOfSatisfying(BackupException.class,error -> assertThat(error.code()).isEqualTo("BACKUP_PG_DUMP_EXECUTABLE_INVALID"));
        runner.dumpVersion="pg_dump (PostgreSQL) 17.9";
        assertThatThrownBy(() -> service(runner).create(source(),directory,1024,SERVER_VERSION_NUMBER,"snapshot",preflight()))
                .isInstanceOfSatisfying(BackupException.class,error -> assertThat(error.code()).isEqualTo("BACKUP_TOOL_VERSION_MISMATCH"));
        assertThat(directory).isEmptyDirectory();
    }

    @Test
    void rejectsARejectedPreflightBeforeTouchingTheBackupDirectory() throws Exception {
        Path source = source();
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("rejected"));
        var runner = new FakeRunner();
        PreflightReport rejected = new PreflightReport(
                "Migración de datos",
                "A".repeat(64),
                "2026-08-20T12:00:00Z",
                0,
                165,
                165,
                "RECHAZADO",
                List.of(),
                Map.of());

        assertThatThrownBy(() -> service(runner).create(
                source,
                backupDirectory,
                1_024,
                SERVER_VERSION_NUMBER,
                "safe-snapshot",
                rejected)).isInstanceOf(BackupException.class);

        assertThat(runner.invocations).isEmpty();
        assertThat(backupDirectory).isEmptyDirectory();
    }

    @Test
    void deletesOwnedStagingWhenDumpCatalogOrArchiveValidationFails() throws Exception {
        Path source = source();

        Path dumpFailureDirectory = Files.createDirectory(temporaryDirectory.resolve("dump-failure"));
        var dumpFailure = new FakeRunner();
        dumpFailure.dumpExitCode = 9;
        assertThatThrownBy(() -> service(dumpFailure).create(
                source, dumpFailureDirectory, 1_024, SERVER_VERSION_NUMBER, "snapshot", preflight()))
                .isInstanceOf(BackupException.class);
        assertThat(dumpFailureDirectory).isEmptyDirectory();

        Path restoreFailureDirectory = Files.createDirectory(temporaryDirectory.resolve("restore-failure"));
        var restoreFailure = new FakeRunner();
        restoreFailure.restoreExitCode = 8;
        assertThatThrownBy(() -> service(restoreFailure).create(
                source, restoreFailureDirectory, 1_024, SERVER_VERSION_NUMBER, "snapshot", preflight()))
                .isInstanceOf(BackupException.class);
        assertThat(restoreFailureDirectory).isEmptyDirectory();

        Path invalidDirectory = Files.createDirectory(temporaryDirectory.resolve("invalid-archive"));
        var invalidArchive = new FakeRunner();
        invalidArchive.archive = "not-a-custom-archive".getBytes(StandardCharsets.UTF_8);
        assertThatThrownBy(() -> service(invalidArchive).create(
                source, invalidDirectory, 1_024, SERVER_VERSION_NUMBER, "snapshot", preflight()))
                .isInstanceOf(BackupException.class);
        assertThat(invalidArchive.invocations).hasSize(3);
        assertThat(invalidDirectory).isEmptyDirectory();
    }

    @Test
    void rejectsInvalidDirectoriesAndInsufficientSpaceBeforeStaging() throws Exception {
        Path source = source();
        var runner = new FakeRunner();
        var service = service(runner);

        assertThatThrownBy(() -> service.create(
                source,
                temporaryDirectory.resolve("missing"),
                1,
                SERVER_VERSION_NUMBER,
                "snapshot",
                preflight())).isInstanceOf(BackupException.class);

        Path directory = Files.createDirectory(temporaryDirectory.resolve("space"));
        long usable = Files.getFileStore(directory).getUsableSpace();
        assertThatThrownBy(() -> service.create(
                source,
                directory,
                usable,
                SERVER_VERSION_NUMBER,
                "snapshot",
                preflight())).isInstanceOf(BackupException.class);
        assertThat(runner.invocations).isEmpty();
    }

    @Test
    void rejectsASymbolicBackupDirectoryWhenThePlatformSupportsIt() throws Exception {
        Path source = source();
        Path realDirectory = Files.createDirectory(temporaryDirectory.resolve("real"));
        Path symbolicDirectory = temporaryDirectory.resolve("symbolic");
        try {
            Files.createSymbolicLink(symbolicDirectory, realDirectory);
        } catch (IOException | UnsupportedOperationException exception) {
            Assumptions.abort("El sistema no permite crear enlaces simbólicos");
        }

        assertThatThrownBy(() -> service(new FakeRunner()).create(
                source,
                symbolicDirectory,
                1,
                SERVER_VERSION_NUMBER,
                "snapshot",
                preflight())).isInstanceOf(BackupException.class);
    }

    @Test
    void calculatesTheExactSpaceAndDumpLimitsAndRejectsOverflow() {
        assertThat(PostgreSqlBackupService.maximumDumpBytes(4)).isEqualTo(5);
        assertThat(PostgreSqlBackupService.maximumDumpBytes(5)).isEqualTo(7);
        assertThat(PostgreSqlBackupService.requiredFreeBytes(0))
                .isEqualTo(PostgreSqlBackupService.SAFETY_RESERVE_BYTES);
        assertThat(PostgreSqlBackupService.requiredFreeBytes(4))
                .isEqualTo(PostgreSqlBackupService.SAFETY_RESERVE_BYTES + 5);
        assertThatThrownBy(() -> PostgreSqlBackupService.requiredFreeBytes(Long.MAX_VALUE))
                .isInstanceOf(BackupException.class);
    }

    private PostgreSqlBackupService service(ExternalCommandRunner runner) {
        return service(properties(), runner, BackupPublisher.hardLinkCreateNew());
    }

    private PostgreSqlBackupService service(
            ExternalCommandRunner runner,
            BackupPublisher publisher) {
        return service(properties(), runner, publisher);
    }

    private PostgreSqlBackupService service(
            MigrationProperties properties,
            ExternalCommandRunner runner,
            BackupPublisher publisher) {
        return new PostgreSqlBackupService(
                properties,
                runner,
                Clock.fixed(Instant.parse("2026-08-20T12:00:00Z"), ZoneOffset.UTC),
                () -> BACKUP_TOKEN,
                publisher);
    }

    private Path source() throws IOException {
        Path source = temporaryDirectory.resolve("private-source-name.dat");
        if (!Files.exists(source)) {
            Files.writeString(source, "source");
        }
        return source;
    }

    private MigrationProperties properties() {
        var properties = new MigrationProperties();
        properties.setPgDumpCommand(dumpExecutable.toAbsolutePath().toString());
        properties.setPgRestoreCommand(restoreExecutable.toAbsolutePath().toString());
        properties.setPgCommandTimeout(Duration.ofSeconds(5));
        properties.getDatabase().setUrl("jdbc:postgresql://localhost:5432/private_database?sslmode=require");
        properties.getDatabase().setUsername("technical-user");
        properties.getDatabase().setPassword(" private-password ");
        return properties;
    }

    private static PreflightReport preflight() {
        return new PreflightReport(
                "Migración de datos",
                "A".repeat(64),
                "2026-08-20T12:00:00Z",
                0,
                165,
                165,
                "APTO",
                List.of(),
                Map.of());
    }

    private static final class FakeRunner implements ExternalCommandRunner {
        private final List<CommandRequest> invocations = new ArrayList<>();
        private byte[] archive = ARCHIVE;
        private String dumpVersion = "pg_dump (PostgreSQL) 18.3";
        private String restoreVersion = "pg_restore (PostgreSQL) 18.3";
        private int dumpExitCode;
        private int restoreExitCode;
        private int dumpVersionExitCode;
        private int restoreVersionExitCode;

        @Override
        public CommandResult run(CommandRequest request) {
            invocations.add(request);
            if (request.command().contains("--version")) {
                String version = request.command().getFirst().toLowerCase().endsWith("pg_dump.exe")
                        ? dumpVersion
                        : restoreVersion;
                int code=request.command().getFirst().toLowerCase().endsWith("pg_dump.exe") ? dumpVersionExitCode : restoreVersionExitCode;
                return new CommandResult(code, version, version.length());
            }
            if (request.command().contains("--format=custom")) {
                try {
                    request.standardOutput().write(archive);
                    request.standardOutput().flush();
                } catch (IOException exception) {
                    throw new UncheckedIOException(exception);
                }
                return new CommandResult(dumpExitCode, "", archive.length);
            }
            return new CommandResult(restoreExitCode, "", 0);
        }
    }
}
