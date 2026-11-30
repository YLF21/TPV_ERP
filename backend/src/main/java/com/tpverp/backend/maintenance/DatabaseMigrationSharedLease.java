package com.tpverp.backend.maintenance;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Objects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.DisposableBean;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;

/**
 * Keeps a PostgreSQL session-level shared lease while the normal backend is alive.
 * The offline migration process must acquire the exclusive form of the same key.
 */
@Component
public final class DatabaseMigrationSharedLease implements SmartLifecycle, DisposableBean {

    public static final String LOCK_KEY = "TPV_ERP_MIGRACION_DATOS";

    static final String ACQUIRE_SQL =
            "select pg_try_advisory_lock_shared(hashtextextended(?, 0))";
    static final String RELEASE_SQL =
            "select pg_advisory_unlock_shared(hashtextextended(?, 0))";

    private static final Logger LOGGER =
            LoggerFactory.getLogger(DatabaseMigrationSharedLease.class);

    private final LeaseConnectionFactory connectionFactory;
    private final String lockKey;
    private Connection leaseConnection;
    private boolean running;

    @Autowired
    public DatabaseMigrationSharedLease(JdbcConnectionDetails connectionDetails) {
        this(dedicatedConnectionFactory(connectionDetails), LOCK_KEY);
    }

    DatabaseMigrationSharedLease(LeaseConnectionFactory connectionFactory, String lockKey) {
        this.connectionFactory = Objects.requireNonNull(connectionFactory, "connectionFactory");
        this.lockKey = Objects.requireNonNull(lockKey, "lockKey");
        if (lockKey.isBlank()) {
            throw new IllegalArgumentException("lockKey no puede estar vacio");
        }
    }

    @Override
    public synchronized void start() {
        if (running) {
            return;
        }

        Connection candidate = null;
        try {
            candidate = connectionFactory.open();
            boolean acquired;
            try (var statement = candidate.prepareStatement(ACQUIRE_SQL)) {
                statement.setString(1, lockKey);
                try (var result = statement.executeQuery()) {
                    acquired = result.next() && result.getBoolean(1);
                }
            }
            if (!acquired) {
                throw new IllegalStateException(
                        "La base de datos esta en mantenimiento por una migracion de datos");
            }
            leaseConnection = candidate;
            running = true;
        } catch (SQLException exception) {
            close(candidate);
            throw new IllegalStateException(
                    "No se pudo adquirir el bloqueo de mantenimiento de la base de datos",
                    exception);
        } catch (RuntimeException exception) {
            close(candidate);
            throw exception;
        }
    }

    @Override
    public synchronized void stop() {
        Connection current = leaseConnection;
        leaseConnection = null;
        running = false;
        if (current == null) {
            return;
        }
        try (var statement = current.prepareStatement(RELEASE_SQL)) {
            statement.setString(1, lockKey);
            try (var ignored = statement.executeQuery()) {
                // Closing the dedicated connection also releases the session lock.
            }
        } catch (SQLException exception) {
            LOGGER.warn("No se pudo liberar explicitamente el bloqueo compartido de migracion", exception);
        } finally {
            close(current);
        }
    }

    @Override
    public synchronized boolean isRunning() {
        return running;
    }

    @Override
    public void destroy() {
        stop();
    }

    @Override
    public boolean isAutoStartup() {
        return true;
    }

    @Override
    public int getPhase() {
        return Integer.MIN_VALUE;
    }

    private static void close(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (SQLException exception) {
            LOGGER.warn("No se pudo cerrar la conexion del bloqueo compartido de migracion", exception);
        }
    }

    private static LeaseConnectionFactory dedicatedConnectionFactory(
            JdbcConnectionDetails connectionDetails) {
        Objects.requireNonNull(connectionDetails, "connectionDetails");
        String jdbcUrl = connectionDetails.getJdbcUrl();
        String username = connectionDetails.getUsername();
        String password = connectionDetails.getPassword();
        return () -> DriverManager.getConnection(jdbcUrl, username, password);
    }

    @FunctionalInterface
    interface LeaseConnectionFactory {
        Connection open() throws SQLException;
    }
}
