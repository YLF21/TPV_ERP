package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopGatewayFreshInstallationPostgreSqlTest.*;
import static com.tpverp.tools.migration.MigrationImportSql.update;
import static org.assertj.core.api.Assertions.assertThat;

import com.tpverp.tools.migration.backup.ExternalCommandRunner.CommandRequest;
import com.tpverp.tools.migration.backup.ProcessExternalCommandRunner;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.SecureRandom;
import java.time.Duration;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Real Windows package, real IPC/engine/PostgreSQL, synthetic data, explicit opt-in only. */
@EnabledIfEnvironmentVariable(named = "TPV_MIGRATION_PACKAGED_E2E", matches = "1")
class DesktopPackagedElectronPostgreSqlTest {
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void packagedUiRollsBackRecoversCommittedImportAndRestoresVerifiedBackup() throws Exception {
        Path frontend = Path.of("../../frontend").toAbsolutePath().normalize();
        Path executable = Path.of(required("TPV_MIGRATION_PACKAGED_EXE")).toAbsolutePath().normalize();
        assertThat(executable).isRegularFile();
        assertThat(Path.of(required("TPV_MIGRATION_ERP_TEST_CLASSPATH_FILE"))).isRegularFile();
        Path run = Files.createTempDirectory(Files.createDirectories(frontend.resolve("output/playwright")), "migration-packaged-");
        Path backups = Files.createDirectory(run.resolve("backups"));
        Path profile = Files.createDirectory(run.resolve("profile"));
        Path source = DesktopImportPostgreSqlTest.createSource(run.resolve("synthetic-source.BHB"), 10_000, true, true);
        var fixture = new DesktopGatewayFreshInstallationPostgreSqlTest();
        ObjectNode planDocument = json.createObjectNode().put("format", "MIGRACION_DATOS_PLAN_V1");
        try (var session = new DesktopMigrationSession()) {
            session.open(source);
            planDocument.set("plan", fixture.plan(session.sourceSha256()));
            var resolution = json.valueToTree(session.resolutions());
            for (var party : resolution.path("parties")) {
                ((ObjectNode) party).put("resolvedDocumentType", "OTRO").put("resolvedDocumentNumber",
                        "PACKAGED-SYNTHETIC-" + party.path("kind").asText() + "-" + party.path("sourceId").asText());
            }
            planDocument.set("resolution", resolution);
        }
        Path plan = run.resolve("synthetic-plan.json");
        Files.writeString(plan, json.writeValueAsString(planDocument));
        Path migrations = Path.of("../../backend/src/main/resources/db/migration").toAbsolutePath().normalize();
        try (var databases = new OwnedDatabases()) {
            String target = databases.create("source"), restore = databases.create("restore");
            UUID company = UUID.randomUUID(), store = UUID.randomUUID();
            migrate(databases, target, migrations, "307");
            try (var connection = databases.connection(target)) {
                initializeFreshInstallation(connection, company, store);
                update(connection, "analyze");
            }
            migrate(databases, target, migrations, "310");
            List<String> tables;
            try (var connection = databases.connection(target)) {
                tables = persistentTables(connection);
                // Late failure: masters, stock and balances have already been written inside the transaction.
                update(connection, "alter table documento add constraint packaged_e2e_fail_history check (estado <> 'HISTORICO') not valid");
            }
            byte[] key = new byte[32]; new SecureRandom().nextBytes(key);
            Map<String, String> environment = Map.ofEntries(
                    Map.entry("TPV_DB_URL", databases.url(target)), Map.entry("TPV_DB_USERNAME", databases.user),
                    Map.entry("TPV_DB_PASSWORD", databases.password),
                    Map.entry("TPV_MIGRATION_PROFILE_DIRECTORY", profile.toString()),
                    Map.entry("TPV_MIGRATION_LOCK_DIRECTORY", run.resolve("locks").toString()),
                    Map.entry("TPV_MIGRATION_RESOLUTION_KEY", Base64.getEncoder().encodeToString(key)),
                    Map.entry("TPV_PG_DUMP_COMMAND", setting("TPV_PG_DUMP_COMMAND", "C:\\Program Files\\PostgreSQL\\18\\bin\\pg_dump.exe")),
                    Map.entry("TPV_PG_RESTORE_COMMAND", setting("TPV_PG_RESTORE_COMMAND", "C:\\Program Files\\PostgreSQL\\18\\bin\\pg_restore.exe")));
            Path config = run.resolve("fixture.json");
            Files.writeString(config, json.writeValueAsString(Map.of("executable", executable.toString(), "source", source.toString(),
                    "plan", plan.toString(), "backups", backups.toString(), "companyId", company.toString(), "storeId", store.toString(), "output", run.toString())));
            runUi(frontend, config, "rollback", environment);
            try (var connection = databases.connection(target)) {
                assertThat(scalar(connection, "select count(*) from producto")).isEqualTo("1");
                for (String table : List.of("cliente", "proveedor", "existencia", "vale", "miembro", "documento", "documento_linea"))
                    assertThat(scalar(connection, "select count(*) from " + table)).as("rolled back " + table).isEqualTo("0");
                assertThat(scalar(connection, "select count(*) from tienda where migracion_datos is not null")).isEqualTo("0");
                update(connection, "alter table documento drop constraint packaged_e2e_fail_history");
            }
            runUi(frontend, config, "lost-reply", environment);
            var receipt = json.readTree(Files.readString(run.resolve("committed-receipt.json")));
            assertThat(receipt.path("completed").asBoolean()).isTrue();
            try (var connection = databases.connection(target)) {
                fixture.verifyImported(connection, receipt);
                assertThat(persistentTables(connection)).containsExactlyElementsOf(tables);
            }
            runUi(frontend, config, "recover", environment);
            runUi(frontend, config, "receipt-150", environment);
            runErpReads(run, company, store, environment, databases, target);
            // A fresh packaged process recovered the durable receipt and blocked every second import.
            try (var connection = databases.connection(target)) { fixture.verifyImported(connection, receipt); }
            Path archive = backups.resolve("migracion-datos-" + receipt.path("backupToken").asText() + ".dump");
            Path manifestFile = run.resolve("prepared-manifest.json");
            assertThat(archive).isRegularFile();
            assertThat(manifestFile).isRegularFile();
            var manifest = json.readTree(Files.readString(manifestFile));
            DesktopMigrationGateway.verifyFile(archive, manifest.path("backupSha256").asText());
            var restored = new ProcessExternalCommandRunner().run(CommandRequest.discard(List.of(
                    environment.get("TPV_PG_RESTORE_COMMAND"), "--no-password", "--exit-on-error", "--single-transaction",
                    "--no-owner", "--no-privileges", "--dbname=" + databases.url(restore).substring("jdbc:".length()),
                    "--username=" + databases.user, archive.toString()), Map.of("PGPASSWORD", databases.password), Duration.ofMinutes(5)));
            assertThat(restored.exitCode()).isZero();
            try (var connection = databases.connection(restore)) {
                assertThat(persistentTables(connection)).containsExactlyElementsOf(tables);
                assertThat(scalar(connection, "select count(*) from producto")).isEqualTo("1");
                assertThat(scalar(connection, "select count(*) from documento")).isEqualTo("0");
                assertThat(scalar(connection, "select count(*) from tienda where migracion_datos is not null")).isEqualTo("0");
                assertThat(scalar(connection, "select max(version::integer) from flyway_schema_history where success")).isEqualTo("310");
            }
            DesktopMigrationGateway.verifyFile(archive, manifest.path("backupSha256").asText());
            DesktopMigrationGateway.verifyFile(source, planDocument.path("plan").path("sourceSha256").asText());
        }
        Files.writeString(run.resolve("verified.json"), json.writeValueAsString(Map.of(
                "packagedUi", true, "products", 10_000, "rollback", true, "lostReplyRecoveredAfterRestart", true,
                "duplicateImportBlocked", true, "backupRestoredToSecondOwnedDatabase", true,
                "ownedDatabasesDropped", true, "realPayments", false, "erpRepositoryReadPathsVerified", true, "erpHttpReadPathsVerified", false)));
        System.out.println("PACKAGED_E2E_VERIFIED artifacts=" + run);
    }

    private void runUi(Path frontend, Path config, String phase, Map<String, String> environment) throws Exception {
        var builder = new ProcessBuilder(setting("TPV_NODE_COMMAND", "node"), "scripts/migration-packaged-e2e.mjs", config.toString(), phase)
                .directory(frontend.toFile()).redirectErrorStream(true).redirectOutput(config.resolveSibling(phase + ".log").toFile());
        builder.environment().putAll(environment);
        builder.environment().remove("ELECTRON_RUN_AS_NODE");
        var process = builder.start();
        boolean completed = process.waitFor(8, java.util.concurrent.TimeUnit.MINUTES);
        if (!completed) { process.descendants().forEach(ProcessHandle::destroy); process.destroy(); }
        assertThat(completed).as("Packaged UI timed out, inspect %s", config.resolveSibling(phase + ".log")).isTrue();
        assertThat(process.exitValue()).as("Packaged UI phase %s; inspect %s", phase, config.resolveSibling(phase + ".log")).isZero();
    }

    private void runErpReads(Path run, UUID company, UUID store, Map<String, String> environment,
            OwnedDatabases databases, String target) throws Exception {
        Path backend = Path.of("../../backend").toAbsolutePath().normalize();
        Path classpathFile = Path.of(required("TPV_MIGRATION_ERP_TEST_CLASSPATH_FILE"));
        String classpath = backend.resolve("target/test-classes") + java.io.File.pathSeparator
                + backend.resolve("target/classes") + java.io.File.pathSeparator + Files.readString(classpathFile).trim();
        String oid;
        try (var connection = databases.connection(target)) {
            oid = scalar(connection, "select oid from pg_database where datname=current_database()");
        }
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java.exe").toString(),
                "-cp", classpath, "com.tpverp.backend.migration.history.PackagedMigrationReadPathsMain",
                company.toString(), store.toString(), oid, run.resolve("erp-read-paths.json").toString())
                .directory(backend.toFile()).redirectErrorStream(true).redirectOutput(run.resolve("erp-read-paths.log").toFile());
        builder.environment().putAll(environment);
        var process = builder.start();
        boolean completed = process.waitFor(3, java.util.concurrent.TimeUnit.MINUTES);
        if (!completed) process.destroy();
        assertThat(completed).as("ERP read paths timed out: %s", run).isTrue();
        assertThat(process.exitValue()).as("ERP repository read paths: %s", run.resolve("erp-read-paths.log")).isZero();
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Missing test setting: " + name);
        return value;
    }
    private static String setting(String name, String fallback) {
        String value = System.getenv(name); return value == null || value.isBlank() ? fallback : value;
    }
}
