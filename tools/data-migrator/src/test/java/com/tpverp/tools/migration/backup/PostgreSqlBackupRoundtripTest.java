package com.tpverp.tools.migration.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tpverp.tools.migration.backup.ExternalCommandRunner.CommandRequest;
import com.tpverp.tools.migration.config.MigrationProperties;
import com.tpverp.tools.migration.preflight.PreflightReport;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;

/** Opt-in: never connects to TPV_DB_URL or restores into an existing database. */
@EnabledIfEnvironmentVariable(named = "TPV_MIGRATION_BACKUP_ROUNDTRIP", matches = "1")
class PostgreSqlBackupRoundtripTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void restoresThePublishedArchiveIntoANewDatabaseWithSnapshotAndConstraintsIntact() throws Exception {
        try (var databases = new EphemeralDatabases()) {
            String sourceDatabase = databases.create("source");
            String restoreDatabase = databases.create("restore");
            Path sourceFile = Files.writeString(temporaryDirectory.resolve("synthetic-source.dat"), "synthetic");
            Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("backups"));
            var properties = new MigrationProperties();
            properties.getDatabase().setUrl(databases.url(sourceDatabase));
            properties.getDatabase().setUsername(databases.user);
            properties.getDatabase().setPassword(databases.password);
            properties.setPgDumpCommand(required("TPV_PG_DUMP_COMMAND"));
            properties.setPgRestoreCommand(required("TPV_PG_RESTORE_COMMAND"));
            properties.setPgCommandTimeout(Duration.ofSeconds(45));
            var runner = new ProcessExternalCommandRunner();
            BackupManifest manifest;
            try (Connection source = databases.connection(sourceDatabase)) {
                seed(source);
                source.setAutoCommit(false);
                source.setTransactionIsolation(Connection.TRANSACTION_REPEATABLE_READ);
                String snapshot = scalar(source, "select pg_export_snapshot()");
                long databaseBytes = Long.parseLong(scalar(source, "select pg_database_size(current_database())"));
                int serverVersion = Integer.parseInt(scalar(source, "show server_version_num"));
                // A later committed row must not appear in this snapshot's archive.
                try (Connection later = databases.connection(sourceDatabase)) {
                    execute(later, "insert into backup_fixture.party(id, code, name) values (99, 'LATER', 'Later synthetic')");
                }
                manifest = new PostgreSqlBackupService(properties, runner).create(
                        sourceFile, backupDirectory, databaseBytes, serverVersion, snapshot, preflight());
                source.rollback();
            }
            Path archive = backupDirectory.resolve("migracion-datos-" + manifest.backupToken() + ".dump");
            byte[] archiveBytes = Files.readAllBytes(archive);
            assertThat(manifest.backupBytes()).isEqualTo(archiveBytes.length);
            assertThat(manifest.backupSha256()).isEqualTo(HexFormat.of().withUpperCase()
                    .formatHex(MessageDigest.getInstance("SHA-256").digest(archiveBytes)));
            assertThat(manifest.archiveValidation()).isEqualTo("ARCHIVE_CATALOG_READABLE");
            assertThat(manifest.automaticRestorePerformed()).isFalse();
            try (var files = Files.list(backupDirectory)) {
                assertThat(files.toList()).containsExactly(archive);
            }

            // No --clean, --create or destination supplied by environment: only our empty database.
            var result = runner.run(CommandRequest.discard(List.of(
                            properties.getPgRestoreCommand(), "--no-password", "--exit-on-error",
                            "--single-transaction", "--no-owner", "--no-privileges",
                            "--dbname=" + databases.url(restoreDatabase).substring("jdbc:".length()),
                            "--username=" + databases.user, archive.toString()),
                    Map.of("PGPASSWORD", databases.password), Duration.ofSeconds(45)));
            assertThat(result.exitCode()).as("pg_restore completed successfully").isZero();

            try (Connection restored = databases.connection(restoreDatabase);
                    Connection source = databases.connection(sourceDatabase)) {
                assertThat(scalar(source, "select count(*) from backup_fixture.party")).isEqualTo("3");
                assertThat(scalar(restored, "select count(*) from backup_fixture.party")).isEqualTo("2");
                assertThat(scalar(restored, "select code || ':' || name from backup_fixture.party where id=1"))
                        .isEqualTo("000012:Prueba ñ 中文");
                assertThat(scalar(restored, "select optional_note is null from backup_fixture.party where id=1"))
                        .isEqualTo("t");
                assertThat(new BigDecimal(scalar(restored, "select total from backup_reports.total")))
                        .isEqualByComparingTo("123456789.123456");
                assertThat(scalar(restored, "select encode(payload, 'hex') from backup_fixture.document where id=1"))
                        .isEqualTo("00017fff");
                assertThat(scalar(restored, "select issued_at from backup_fixture.document where id=1"))
                        .startsWith("2026-09-26 12:34:56");
                assertThat(scalar(restored, "insert into backup_fixture.party(code,name) values ('000014','Synthetic') returning id"))
                        .isEqualTo("3");
                assertThatThrownBy(() -> execute(restored,
                        "insert into backup_fixture.document(party_id, amount) values (99999,1)"))
                        .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23503"));
                assertThatThrownBy(() -> execute(restored,
                        "insert into backup_fixture.document(party_id, amount) values (1,-1)"))
                        .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("23514"));
                assertThatThrownBy(() -> execute(restored, "update backup_fixture.document set amount=1 where id=1"))
                        .isInstanceOfSatisfying(SQLException.class, error -> assertThat(error.getSQLState()).isEqualTo("P0001"));
            }
            // Verification never edits the retained archive or claims automatic production recovery.
            assertThat(Files.readAllBytes(archive)).isEqualTo(archiveBytes);
        }
    }

    private static void seed(Connection connection) throws SQLException {
        execute(connection, "create schema backup_fixture");
        execute(connection, "create schema backup_reports");
        execute(connection, """
                create table backup_fixture.party (
                    id bigint generated by default as identity primary key,
                    code text not null unique, name text not null, optional_note text)
                """);
        execute(connection, """
                create table backup_fixture.document (
                    id bigint generated by default as identity primary key,
                    party_id bigint not null references backup_fixture.party,
                    amount numeric(19,6) not null check (amount >= 0),
                    issued_at timestamp, payload bytea)
                """);
        execute(connection, "insert into backup_fixture.party(code,name) values ('000012','Prueba ñ 中文'),('000013','Synthetic')");
        execute(connection, """
                insert into backup_fixture.document(party_id,amount,issued_at,payload)
                values (1,123456789.123456,'2026-09-26 12:34:56.123456',decode('00017fff','hex'))
                """);
        execute(connection, "create view backup_reports.total as select sum(amount) as total from backup_fixture.document");
        execute(connection, """
                create function backup_fixture.immutable_document() returns trigger language plpgsql as $$
                begin raise exception 'SYNTHETIC_IMMUTABLE'; end $$
                """);
        execute(connection, """
                create trigger immutable_document before update or delete on backup_fixture.document
                for each row execute function backup_fixture.immutable_document()
                """);
    }

    private static PreflightReport preflight() {
        // Synthetic accepted fixture, not certification of any ERP destination's preflight.
        return new PreflightReport("Migración de datos", "A".repeat(64), "2026-09-26T00:00:00Z",
                0, 165, 165, "APTO", List.of(), Map.of());
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalStateException("Missing test setting: " + name);
        return value;
    }

    private static String scalar(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(15);
            try (var result = statement.executeQuery(sql)) {
                if (!result.next()) throw new SQLException("TEST_RESULT_MISSING");
                return result.getString(1);
            }
        }
    }

    private static void execute(Connection connection, String sql) throws SQLException {
        try (var statement = connection.createStatement()) {
            statement.setQueryTimeout(15);
            statement.execute(sql);
        }
    }

    private static final class EphemeralDatabases implements AutoCloseable {
        private final String adminUrl = required("TPV_MIGRATION_BACKUP_TEST_ADMIN_URL");
        private final String user = required("TPV_ERP_TEST_DB_USER");
        private final String password = required("TPV_ERP_TEST_DB_PASSWORD");
        private final String prefix = "migrator_backup_test_" + UUID.randomUUID().toString().replace("-", "");
        private final List<OwnedDatabase> created = new ArrayList<>();

        private EphemeralDatabases() {
            if (!adminUrl.matches("jdbc:postgresql://(?:localhost|127\\.0\\.0\\.1|\\[::1\\]):[0-9]{1,5}/postgres")) {
                throw new IllegalArgumentException("Roundtrip requires an explicit localhost postgres maintenance URL");
            }
        }

        private String create(String suffix) throws SQLException {
            String name = prefix + "_" + suffix;
            validateName(name);
            try (Connection admin = DriverManager.getConnection(adminUrl, user, password)) {
                execute(admin, "create database " + name + " template template0");
                long oid = Long.parseLong(scalar(admin, "select oid from pg_database where datname='" + name + "'"));
                created.add(new OwnedDatabase(name, oid));
            }
            return name;
        }

        private void validateName(String name) {
            if (!name.matches("migrator_backup_test_[a-f0-9]{32}_(source|restore)")
                    || !(name.equals(prefix + "_source") || name.equals(prefix + "_restore"))) {
                throw new IllegalArgumentException("TEST_DATABASE_NOT_OWNED");
            }
        }

        private String url(String name) {
            validateName(name);
            if (created.stream().noneMatch(database -> database.name().equals(name))) {
                throw new IllegalStateException("TEST_DATABASE_NOT_CREATED");
            }
            return adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + name;
        }

        private Connection connection(String name) throws SQLException {
            return DriverManager.getConnection(url(name), user, password);
        }

        @Override
        public void close() throws SQLException {
            SQLException failure = null;
            for (OwnedDatabase database : created.reversed()) {
                validateName(database.name());
                try (Connection admin = DriverManager.getConnection(adminUrl, user, password)) {
                    long currentOid = Long.parseLong(scalar(admin,
                            "select oid from pg_database where datname='" + database.name() + "'"));
                    if (currentOid != database.oid()) throw new SQLException("TEST_DATABASE_IDENTITY_CHANGED");
                    // No FORCE/termination: unexpected external sessions cause a visible cleanup failure.
                    execute(admin, "drop database " + database.name());
                } catch (SQLException error) {
                    if (failure == null) failure = error; else failure.addSuppressed(error);
                }
            }
            if (failure != null) throw failure;
        }

        private record OwnedDatabase(String name, long oid) {}
    }
}
