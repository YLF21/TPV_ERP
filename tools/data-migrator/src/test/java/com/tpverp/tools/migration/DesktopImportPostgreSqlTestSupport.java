package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assumptions.assumeTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Map;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.callback.Callback;
import org.flywaydb.core.api.callback.Context;
import org.flywaydb.core.api.callback.Event;

/** Real migration schema isolated from every store and removed on close. */
final class DesktopImportPostgreSqlTestSupport implements AutoCloseable {
    final String schema = "desktop_import_test_" + UUID.randomUUID().toString().replace("-", "");
    final String url = configured("TPV_ERP_TEST_DB_URL", "jdbc:postgresql://localhost:5432/tpv_erp_test");
    final String user = configured("TPV_ERP_TEST_DB_USER", "postgres");
    final String password = configured("TPV_ERP_TEST_DB_PASSWORD", "admin");

    DesktopImportPostgreSqlTestSupport() throws SQLException {
        this("310");
    }

    DesktopImportPostgreSqlTestSupport(String targetVersion) throws SQLException {
        boolean available;
        try (var ignored = DriverManager.getConnection(url, user, password)) { available = true; }
        catch (SQLException e) { available = false; }
        assumeTrue(available, "PostgreSQL de pruebas no disponible");
        Path resources = Path.of("../../backend/src/main/resources/db/migration").toAbsolutePath().normalize();
        assumeTrue(Files.isDirectory(resources), "Migraciones backend no disponibles");
        try {
            Flyway.configure().dataSource(url, user, password).schemas(schema).defaultSchema(schema)
                    .createSchemas(true).locations("filesystem:" + resources).target(targetVersion)
                    .configuration(Map.of("flyway.postgresql.transactional.lock", "false"))
                    .callbacks(new ExtensionSearchPath()).load().migrate();
        } catch (RuntimeException error) {
            close(); throw error;
        }
    }

    Connection connection() throws SQLException {
        Connection connection = DriverManager.getConnection(url, user, password);
        try (var statement = connection.createStatement()) { statement.execute("set search_path to " + schema + ",public"); }
        return connection;
    }

    @Override public void close() throws SQLException {
        if (!schema.matches("desktop_import_test_[a-f0-9]{32}")) throw new IllegalStateException("TEST_SCHEMA_INVALID");
        try (var connection = DriverManager.getConnection(url, user, password); var statement = connection.createStatement()) {
            statement.execute("drop schema if exists " + schema + " cascade");
        }
    }

    private static String configured(String name, String fallback) {
        String value = System.getenv(name); return value == null || value.isBlank() ? fallback : value;
    }

    private static final class ExtensionSearchPath implements Callback {
        @Override public boolean supports(Event event, Context context) { return event == Event.BEFORE_EACH_MIGRATE; }
        @Override public boolean canHandleInTransaction(Event event, Context context) { return true; }
        @Override public String getCallbackName() { return "test extension schema"; }
        @Override public void handle(Event event, Context context) {
            try (var statement = context.getConnection().createStatement()) {
                statement.execute("""
                        select set_config('search_path',current_setting('search_path')||','||quote_ident(n.nspname),false)
                        from pg_extension e join pg_namespace n on n.oid=e.extnamespace
                        where e.extname='pg_trgm' and n.nspname <> all(current_schemas(false))
                        """);
            } catch (SQLException e) { throw new IllegalStateException("TEST_EXTENSION_PATH_FAILED", e); }
        }
    }
}
