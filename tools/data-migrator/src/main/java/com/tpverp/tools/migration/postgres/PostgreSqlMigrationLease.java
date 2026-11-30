package com.tpverp.tools.migration.postgres;

import com.tpverp.tools.migration.safety.MigrationLockUnavailableException;
import java.sql.Connection;
import java.sql.SQLException;

public final class PostgreSqlMigrationLease implements AutoCloseable {

    static final String LOCK_KEY = "TPV_ERP_MIGRACION_DATOS";
    static final String ACQUIRE_SQL =
            "select pg_try_advisory_lock(hashtextextended(?, 0))";
    static final String RELEASE_SQL =
            "select pg_advisory_unlock(hashtextextended(?, 0))";

    private final Connection connection;
    private boolean held;

    private PostgreSqlMigrationLease(Connection connection) {
        this.connection = connection;
        this.held = true;
    }

    public static PostgreSqlMigrationLease acquire(Connection connection) {
        try (var statement = connection.prepareStatement(ACQUIRE_SQL)) {
            statement.setString(1, LOCK_KEY);
            try (var result = statement.executeQuery()) {
                if (!result.next() || !result.getBoolean(1)) {
                    throw new MigrationLockUnavailableException(
                            "El destino está siendo utilizado por otra aplicación");
                }
            }
            return new PostgreSqlMigrationLease(connection);
        } catch (MigrationLockUnavailableException exception) {
            throw exception;
        } catch (SQLException exception) {
            throw new IllegalStateException("No se pudo obtener el bloqueo del destino", exception);
        }
    }

    @Override
    public void close() {
        if (!held) {
            return;
        }
        held = false;
        try (var statement = connection.prepareStatement(RELEASE_SQL)) {
            statement.setString(1, LOCK_KEY);
            statement.executeQuery();
        } catch (SQLException ignored) {
            // Closing the owning connection also releases a session advisory lock.
        }
    }
}
