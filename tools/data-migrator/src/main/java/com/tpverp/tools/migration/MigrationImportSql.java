package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import tools.jackson.databind.json.JsonMapper;

/** JDBC primitives shared by import writers. The caller owns the transaction. */
public final class MigrationImportSql {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private MigrationImportSql() {}

    public static UUID id(UUID migrationId, String namespace, String key) {
        return UUID.nameUUIDFromBytes((migrationId + ":" + namespace + ":" + key)
                .getBytes(StandardCharsets.UTF_8));
    }

    public static String hash(Map<String, String> values) {
        return sha256(JSON.writeValueAsBytes(new TreeMap<>(values)));
    }

    public static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().withUpperCase().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA256_UNAVAILABLE", e);
        }
    }

    public static void bind(PreparedStatement statement, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) statement.setObject(i + 1, values[i]);
    }

    public static int update(Connection connection, String sql, Object... values) {
        try (var statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            return statement.executeUpdate();
        } catch (SQLException e) {
            throw new IllegalStateException("IMPORT_WRITE_REJECTED", e);
        }
    }

    public static void reconciliation(Connection connection, UUID migrationId, UUID companyId, UUID storeId,
            String scope, long sourceCount, long importedCount, long omittedCount,
            BigDecimal sourceTotal, BigDecimal targetTotal, String code) {
        update(connection, """
                insert into migracion_reconciliacion(id,migracion_id,empresa_id,tienda_id,ambito,
                    registros_origen,registros_importados,registros_omitidos,registros_error,
                    total_origen,total_importado,conforme,resultado_codigo)
                values (?,?,?,?,?,?,?,?,0,?,?,true,?)
                """, id(migrationId, "RECONCILIACION", scope), migrationId, companyId, storeId, scope,
                sourceCount, importedCount, omittedCount, sourceTotal, targetTotal, code);
    }
}
