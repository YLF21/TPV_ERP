package com.tpverp.tools.migration.postgres;

import com.tpverp.tools.migration.preflight.TargetInspection;
import com.tpverp.tools.migration.preflight.TargetSchemaContract;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

public final class TargetDatabaseInspector {

    /** Display identity comes from the same scoped database snapshot, never renderer labels or JDBC URLs. */
    public Map<String,String> identity(Connection connection, UUID company, UUID store) {
        try (var query = connection.prepareStatement("""
                select e.razon_social,coalesce(t.nombre,''),current_database(),current_schema()
                from tienda t join empresa e on e.id=t.empresa_id where t.id=? and e.id=?
                """)) {
            query.setObject(1,store); query.setObject(2,company);
            try (var row = query.executeQuery()) {
                if (!row.next()) return Map.of();
                return Map.of("companyId",company.toString(),"storeId",store.toString(),
                        "companyName",row.getString(1),"storeName",row.getString(2),
                        "database",row.getString(3),"schema",row.getString(4));
            }
        } catch (SQLException e) { throw new IllegalStateException("TARGET_IDENTITY_UNVERIFIABLE",e); }
    }

    public java.util.Set<String> existingProductIdentifiers(Connection connection, UUID store) {
        var values = new java.util.HashSet<String>();
        try (var query = connection.prepareStatement("select valor from producto_identificador where tienda_id=?")) {
            query.setObject(1, store);
            try (var rows = query.executeQuery()) { while (rows.next()) values.add(rows.getString(1)); }
            return java.util.Set.copyOf(values);
        } catch (SQLException exception) { throw new IllegalStateException("TARGET_IDENTIFIERS_UNREADABLE", exception); }
    }

    static final String ACTIVE_ERP_SESSIONS_SQL = """
            select count(*)
              from sesion s
             where s.revocada_en is null
            """;
    static final String STORE_SQL =
            "select moneda from tienda where id = ? and empresa_id = ?";
    static final String DATABASE_SIZE_SQL =
            "select pg_database_size(current_database())";
    static final String SERVER_VERSION_SQL =
            "select current_setting('server_version_num')::integer";

    public TargetInspection inspect(
            Connection connection,
            UUID companyId,
            UUID storeId,
            int expectedSchemaVersion) {
        try {
            boolean readOnly = "on".equalsIgnoreCase(queryString(connection, "show transaction_read_only"));
            long otherSessions = queryLong(connection, """
                    select count(*)
                      from pg_stat_activity
                     where datname = current_database()
                       and pid <> pg_backend_pid()
                       and backend_type = 'client backend'
                    """);
            long databaseBytes = queryLong(connection, DATABASE_SIZE_SQL);
            int serverVersionNumber = Math.toIntExact(queryLong(connection, SERVER_VERSION_SQL));
            Integer actualVersion = actualSchemaVersion(connection);
            long failedMigrations = actualVersion == null
                    ? -1
                    : queryLong(connection, "select count(*) from flyway_schema_history where not success");
            long missingObjects = missingRequiredObjects(connection);
            if (actualVersion == null
                    || actualVersion != expectedSchemaVersion
                    || failedMigrations != 0
                    || missingObjects != 0) {
                return unavailableTarget(
                        actualVersion,
                        failedMigrations,
                        missingObjects,
                        readOnly,
                        otherSessions,
                        databaseBytes,
                        serverVersionNumber);
            }

            long installations = queryLong(connection, "select count(*) from instalacion");
            StoreResult store = store(connection, companyId, storeId);
            long activeSessions = queryLong(connection, ACTIVE_ERP_SESSIONS_SQL);
            var operationalCounts = new LinkedHashMap<String, Long>();
            for (var query : TargetSchemaContract.operationalQueries()) {
                UUID scopeId = switch (query.scope()) {
                    case COMPANY -> companyId;
                    case STORE -> storeId;
                };
                operationalCounts.put(query.code(), queryLong(connection, query.sql(), scopeId));
            }
            return new TargetInspection(
                    actualVersion,
                    failedMigrations,
                    missingObjects,
                    installations,
                    store.exists(),
                    store.euro(),
                    readOnly,
                    activeSessions,
                    otherSessions,
                    operationalCounts,
                    databaseBytes,
                    serverVersionNumber);
        } catch (SQLException exception) {
            throw new IllegalStateException("No se pudo inspeccionar la base de datos de destino", exception);
        }
    }

    private static TargetInspection unavailableTarget(
            Integer actualVersion,
            long failedMigrations,
            long missingObjects,
            boolean readOnly,
            long otherSessions,
            long databaseBytes,
            int serverVersionNumber) {
        var counts = new LinkedHashMap<String, Long>();
        TargetSchemaContract.operationalQueries().forEach(query -> counts.put(query.code(), -1L));
        return new TargetInspection(
                actualVersion,
                failedMigrations,
                missingObjects,
                -1,
                false,
                false,
                readOnly,
                -1,
                otherSessions,
                counts,
                databaseBytes,
                serverVersionNumber);
    }

    private static Integer actualSchemaVersion(Connection connection) throws SQLException {
        if (!relationExists(connection, "flyway_schema_history")) {
            return null;
        }
        try (var statement = connection.prepareStatement("""
                select max(version::integer)
                  from flyway_schema_history
                 where success
                   and version ~ '^[0-9]+$'
                """)) {
            try (var result = statement.executeQuery()) {
                if (!result.next()) {
                    return null;
                }
                int version = result.getInt(1);
                return result.wasNull() ? null : version;
            }
        }
    }

    private static long missingRequiredObjects(Connection connection) throws SQLException {
        long missing = 0;
        for (String relation : TargetSchemaContract.requiredRelations()) {
            if (!relationExists(connection, relation)) {
                missing++;
            }
        }
        for (String function : TargetSchemaContract.requiredFunctions()) {
            if (!functionExists(connection, function)) {
                missing++;
            }
        }
        for (String trigger : TargetSchemaContract.requiredTriggers()) {
            if (!triggerExists(connection, trigger)) {
                missing++;
            }
        }
        for (String column : TargetSchemaContract.requiredColumns()) {
            int separator = column.indexOf('.');
            try (var query = connection.prepareStatement("""
                    select exists (select 1 from pg_attribute where attrelid=to_regclass(?)
                        and attname=? and attnum>0 and not attisdropped)
                    """)) {
                query.setString(1, column.substring(0, separator));
                query.setString(2, column.substring(separator + 1));
                try (var row = query.executeQuery()) {
                    if (!row.next() || !row.getBoolean(1)) missing++;
                }
            }
        }
        for (String table : java.util.List.of("cliente", "proveedor")) {
            for (String column : java.util.List.of("tipo_documento", "numero_documento")) {
                try (var query = connection.prepareStatement("""
                        select exists (select 1 from pg_attribute where attrelid=to_regclass(?)
                            and attname=? and attnum>0 and not attisdropped and not attnotnull)
                        """)) {
                    query.setString(1, table); query.setString(2, column);
                    try (var row = query.executeQuery()) { if (!row.next() || !row.getBoolean(1)) missing++; }
                }
            }
        }
        return missing;
    }

    private static boolean relationExists(Connection connection, String name) throws SQLException {
        try (var statement = connection.prepareStatement("select to_regclass(?) is not null")) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static boolean functionExists(Connection connection, String name) throws SQLException {
        try (var statement = connection.prepareStatement("select to_regprocedure(?) is not null")) {
            statement.setString(1, name);
            try (var result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static boolean triggerExists(Connection connection, String name) throws SQLException {
        try (var statement = connection.prepareStatement("""
                select exists (
                    select 1
                      from pg_trigger
                     where tgname = ?
                       and tgrelid = to_regclass(format('%I.%I', current_schema(), ?))
                       and tgenabled in ('O', 'A')
                       and not tgisinternal
                )
                """)) {
            statement.setString(1, name);
            statement.setString(2, TargetSchemaContract.triggerTable(name));
            try (var result = statement.executeQuery()) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    private static StoreResult store(Connection connection, UUID companyId, UUID storeId)
            throws SQLException {
        try (var statement = connection.prepareStatement(STORE_SQL)) {
            statement.setObject(1, storeId);
            statement.setObject(2, companyId);
            try (var result = statement.executeQuery()) {
                if (!result.next()) {
                    return new StoreResult(false, false);
                }
                return new StoreResult(true, "EUR".equals(result.getString(1)));
            }
        }
    }

    private static long queryLong(Connection connection, String sql, Object... parameters)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, parameters);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("La consulta de comprobación no devolvió resultado");
                }
                return result.getLong(1);
            }
        }
    }

    private static String queryString(Connection connection, String sql) throws SQLException {
        try (var statement = connection.prepareStatement(sql);
                var result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("La consulta de comprobación no devolvió resultado");
            }
            return result.getString(1);
        }
    }

    private static void bind(PreparedStatement statement, Object[] parameters) throws SQLException {
        for (int index = 0; index < parameters.length; index++) {
            statement.setObject(index + 1, parameters[index]);
        }
    }

    private record StoreResult(boolean exists, boolean euro) {
    }
}
