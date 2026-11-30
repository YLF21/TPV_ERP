package com.tpverp.tools.migration.postgres;

import com.tpverp.tools.migration.config.MigrationProperties;
import java.sql.Connection;
import java.util.Properties;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

public final class TargetConnectionFactory {

    static final String READ_ONLY_TRANSACTION_SQL =
            "set transaction isolation level repeatable read, read only";

    private final MigrationProperties.Database configuration;

    public TargetConnectionFactory(MigrationProperties properties) {
        this.configuration = properties.getDatabase();
    }

    public Connection openReadOnly() {
        String url = required(configuration.getUrl());
        String username = required(configuration.getUsername());
        String password = requiredPassword(configuration.getPassword());
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalStateException("La base de datos configurada no es PostgreSQL");
        }
        var dataSource = new DriverManagerDataSource(url, username, password);
        var connectionProperties = new Properties();
        connectionProperties.setProperty("ApplicationName", "Migración de datos");
        dataSource.setConnectionProperties(connectionProperties);
        Connection connection = null;
        try {
            connection = dataSource.getConnection();
            connection.setReadOnly(true);
            connection.setAutoCommit(false);
            try (var statement = connection.createStatement()) {
                statement.execute(READ_ONLY_TRANSACTION_SQL);
            }
            return connection;
        } catch (Exception exception) {
            closeQuietly(connection);
            throw new IllegalStateException("No se pudo abrir la base de datos de destino", exception);
        }
    }

    private static String required(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("La configuración de base de datos está incompleta");
        }
        return value.trim();
    }

    static String requiredPassword(String value) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("La configuración de base de datos está incompleta");
        }
        return value;
    }

    private static void closeQuietly(Connection connection) {
        if (connection == null) {
            return;
        }
        try {
            connection.close();
        } catch (Exception ignored) {
            // The original connection failure is the relevant one.
        }
    }
}
