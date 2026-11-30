package com.tpverp.backend.maintenance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

class DatabaseMigrationSharedLeasePostgreSqlTest {

    private static final String TRY_EXCLUSIVE_SQL =
            "select pg_try_advisory_lock(hashtextextended(?, 0))";
    private static final String RELEASE_EXCLUSIVE_SQL =
            "select pg_advisory_unlock(hashtextextended(?, 0))";

    @Test
    void sharedAndExclusiveDatabaseLeasesExcludeEachOther() throws Exception {
        var database = DatabaseEnvironment.resolve();
        assumeTrue(database.canConnect(), "PostgreSQL de pruebas no disponible");
        var dataSource = new DriverManagerDataSource(
                database.url(), database.user(), database.password());
        String testKey = DatabaseMigrationSharedLease.LOCK_KEY
                + ":TEST:" + UUID.randomUUID();

        try (var exclusiveConnection = dataSource.getConnection()) {
            assertThat(tryExclusive(exclusiveConnection, testKey)).isTrue();
            try {
                var blockedBackendLease =
                        new DatabaseMigrationSharedLease(dataSource::getConnection, testKey);

                assertThatThrownBy(blockedBackendLease::start)
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("mantenimiento");
                assertThat(blockedBackendLease.isRunning()).isFalse();
            } finally {
                assertThat(releaseExclusive(exclusiveConnection, testKey)).isTrue();
            }
        }

        var backendLease = new DatabaseMigrationSharedLease(dataSource::getConnection, testKey);
        backendLease.start();
        try (var exclusiveConnection = dataSource.getConnection()) {
            assertThat(tryExclusive(exclusiveConnection, testKey)).isFalse();

            backendLease.stop();

            assertThat(tryExclusive(exclusiveConnection, testKey)).isTrue();
            assertThat(releaseExclusive(exclusiveConnection, testKey)).isTrue();
        } finally {
            backendLease.stop();
        }
    }

    @Test
    void anOfflineExclusiveLeaseBlocksTheBackendBeforeFlywayRuns() throws Exception {
        var database = DatabaseEnvironment.resolve();
        assumeTrue(database.canConnect(), "PostgreSQL de pruebas no disponible");
        var dataSource = new DriverManagerDataSource(
                database.url(), database.user(), database.password());
        String testKey = DatabaseMigrationSharedLease.LOCK_KEY
                + ":FLYWAY_TEST:" + UUID.randomUUID();

        try (var exclusiveConnection = dataSource.getConnection()) {
            assertThat(tryExclusive(exclusiveConnection, testKey)).isTrue();
            try {
                var lease = new DatabaseMigrationSharedLease(dataSource::getConnection, testKey);
                var flyway = mock(Flyway.class);
                var strategy = new DatabaseMigrationFlywayStrategy(lease);

                assertThatThrownBy(() -> strategy.migrate(flyway))
                        .isInstanceOf(IllegalStateException.class)
                        .hasMessageContaining("mantenimiento");
                verifyNoInteractions(flyway);
            } finally {
                assertThat(releaseExclusive(exclusiveConnection, testKey)).isTrue();
            }
        }
    }

    private static boolean tryExclusive(Connection connection, String key)
            throws SQLException {
        try (var statement = connection.prepareStatement(TRY_EXCLUSIVE_SQL)) {
            statement.setString(1, key);
            try (var result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static boolean releaseExclusive(Connection connection, String key)
            throws SQLException {
        try (var statement = connection.prepareStatement(RELEASE_EXCLUSIVE_SQL)) {
            statement.setString(1, key);
            try (var result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private record DatabaseEnvironment(String url, String user, String password) {

        private static DatabaseEnvironment resolve() {
            return new DatabaseEnvironment(
                    value("TPV_ERP_TEST_DB_URL", "jdbc:postgresql://localhost:5432/tpv_erp_test"),
                    value("TPV_ERP_TEST_DB_USER", "postgres"),
                    value("TPV_ERP_TEST_DB_PASSWORD", "admin"));
        }

        private boolean canConnect() {
            try (var ignored = DriverManager.getConnection(url, user, password)) {
                return true;
            } catch (SQLException ignored) {
                return false;
            }
        }

        private static String value(String name, String fallback) {
            String configured = System.getenv(name);
            return configured == null || configured.isBlank() ? fallback : configured;
        }
    }
}
