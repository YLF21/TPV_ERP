package com.tpverp.tools.migration.safety;

import com.tpverp.tools.migration.postgres.PostgreSqlMigrationLease;
import com.tpverp.tools.migration.postgres.TargetConnectionFactory;
import java.io.IOException;
import java.sql.Connection;
import java.sql.SQLException;

public final class MigrationSafetySession implements AutoCloseable {

    private final MigrationInstanceLock localLock;
    private final Connection connection;
    private final PostgreSqlMigrationLease databaseLease;
    private boolean closed;

    private MigrationSafetySession(
            MigrationInstanceLock localLock,
            Connection connection,
            PostgreSqlMigrationLease databaseLease) {
        this.localLock = localLock;
        this.connection = connection;
        this.databaseLease = databaseLease;
    }

    static MigrationSafetySession open(
            java.nio.file.Path lockDirectory,
            TargetConnectionFactory connections) {
        MigrationInstanceLock localLock = MigrationInstanceLock.acquire(lockDirectory);
        Connection connection = null;
        try {
            connection = connections.openReadOnly();
            PostgreSqlMigrationLease databaseLease = PostgreSqlMigrationLease.acquire(connection);
            return new MigrationSafetySession(localLock, connection, databaseLease);
        } catch (RuntimeException exception) {
            closeQuietly(connection);
            closeQuietly(localLock);
            throw exception;
        }
    }

    public Connection connection() {
        if (closed) {
            throw new IllegalStateException("La sesión de seguridad ya está cerrada");
        }
        return connection;
    }

    public String exportSnapshot() {
        if (closed) {
            throw new IllegalStateException("La sesión de seguridad ya está cerrada");
        }
        try (var statement = connection.prepareStatement("select pg_export_snapshot()");
                var result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("PostgreSQL no devolvió un snapshot");
            }
            String snapshot = result.getString(1);
            if (snapshot == null || snapshot.isBlank()) {
                throw new SQLException("PostgreSQL devolvió un snapshot vacío");
            }
            return snapshot;
        } catch (SQLException exception) {
            throw new IllegalStateException("PREPARE_SNAPSHOT_EXPORT_FAILED", exception);
        }
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        RuntimeException failure = null;
        try {
            connection.rollback();
        } catch (SQLException exception) {
            failure = new IllegalStateException("No se pudo cerrar la transacción de comprobación", exception);
        }
        databaseLease.close();
        try {
            connection.close();
        } catch (SQLException exception) {
            if (failure == null) {
                failure = new IllegalStateException("No se pudo cerrar la conexión de comprobación", exception);
            }
        }
        try {
            localLock.close();
        } catch (IOException exception) {
            if (failure == null) {
                failure = new IllegalStateException("No se pudo liberar el bloqueo local", exception);
            }
        }
        if (failure != null) {
            throw failure;
        }
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException ignored) {
            // Best effort after a failed acquisition.
        }
    }

    private static void closeQuietly(MigrationInstanceLock localLock) {
        try {
            localLock.close();
        } catch (IOException ignored) {
            // Best effort after a failed acquisition.
        }
    }
}
