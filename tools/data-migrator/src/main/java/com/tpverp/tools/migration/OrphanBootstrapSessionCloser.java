package com.tpverp.tools.migration;

import com.tpverp.tools.migration.preflight.TargetSchemaContract;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import tools.jackson.databind.SerializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** Narrow offline maintenance transaction; never used to relax migration preflight. */
final class OrphanBootstrapSessionCloser {
    // Contract-tested against backend SecurityConfiguration and BearerSessionFilter.
    static final Duration IDLE_TIMEOUT = Duration.ofHours(12);
    static final String EVENT = "BOOTSTRAP_ORPHAN_SESSION_REVOKED";
    private static final JsonMapper JSON = JsonMapper.builder()
            .enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).build();

    Map<String, Object> execute(Connection connection, OrphanBootstrapSessionRequest request, String osUser)
            throws SQLException {
        if (!connection.getAutoCommit() || osUser == null || osUser.isBlank()) fail("TRANSACTION_OR_ACTOR_INVALID");
        boolean originalReadOnly = connection.isReadOnly();
        connection.setReadOnly(!request.apply());
        connection.setAutoCommit(false);
        boolean transactionFinished = false;
        try {
            executeSql(connection, request.apply()
                    ? "set transaction isolation level serializable"
                    : "set transaction isolation level repeatable read, read only");
            executeSql(connection, "set local lock_timeout = '3s'");
            executeSql(connection, "set local statement_timeout = '15s'");
            if (request.apply()) {
                // Fail closed instead of waiting behind a running ERP write. Prevent session activity,
                // new logins and changes to identity/authorization throughout validation and commit.
                executeSql(connection, "lock table empresa, tienda, instalacion, licencia, usuario, rol, sesion "
                        + "in share row exclusive mode nowait");
            }
            if (number(connection, """
                    select count(*) from pg_stat_activity where datname=current_database()
                    and pid<>pg_backend_pid() and backend_type='client backend'
                    """) != 0) fail("OTHER_DATABASE_CLIENTS");
            if (number(connection, "select count(*) from pg_prepared_xacts where database=current_database()") != 0)
                fail("PREPARED_TRANSACTIONS");
            int schema = Math.toIntExact(number(connection, """
                    select coalesce(max(case when version ~ '^[0-9]+$' then version::integer end),0)
                    from flyway_schema_history where success
                    """));
            if ((schema != 308 && schema != 309 && schema != 310)
                    || number(connection, "select count(*) from flyway_schema_history where not success") != 0)
                fail("SCHEMA_UNSUPPORTED");
            Instant now;
            try (var query = connection.prepareStatement("select transaction_timestamp()"); var row = query.executeQuery()) {
                row.next(); now = row.getTimestamp(1).toInstant();
            }
            var context = target(connection, request, schema);
            for (var query : TargetSchemaContract.operationalQueries()) {
                UUID scope = query.scope() == TargetSchemaContract.OperationalScope.COMPANY ? request.company() : request.store();
                if (number(connection, query.sql(), scope) != 0) fail("DESTINATION_NOT_INITIAL");
            }
            if (number(connection, """
                    select count(*) from sesion where revocada_en is null
                    and (ultima_actividad_en is null or ultima_actividad_en > ?)
                    """, Timestamp.from(now.minus(IDLE_TIMEOUT))) != 0) fail("RECENT_SESSION_ACTIVITY");
            if (number(connection, "select count(*) from usuario where protegido and tienda_id is null") != 1
                    || number(connection, "select count(*) from rol where protegido and tienda_id is null") != 1)
                fail("GLOBAL_ADMIN_AMBIGUOUS");

            var before = new ArrayList<Map<String, Object>>();
            for (UUID id : request.sessions()) before.add(session(connection, id, now));
            var scope = new LinkedHashMap<String, Object>();
            scope.put("operation", EVENT);
            scope.put("target", context);
            scope.put("actor", Map.of("type", "TECHNICAL_OPERATOR", "declaredIdentity", request.actor(), "osUser", osUser));
            scope.put("reason", request.reason());
            scope.put("idleTimeoutSeconds", IDLE_TIMEOUT.toSeconds());
            scope.put("before", before);
            String digest = digest(scope);
            if (request.apply() && !MessageDigest.isEqual(digest.getBytes(StandardCharsets.US_ASCII),
                    request.confirmation().getBytes(StandardCharsets.US_ASCII))) fail("CONFIRMATION_CHANGED");
            var auditIds = new ArrayList<UUID>();
            if (request.apply()) {
                for (var previous : before) {
                    UUID id = UUID.fromString((String) previous.get("id"));
                    long version = (Long) previous.get("version");
                    String reason = "TECHNICAL_BOOTSTRAP_ORPHAN_CLOSURE: " + request.reason();
                    int changed = update(connection, """
                            update sesion set revocada_en=?, revocada_por_usuario_id=null, revoke_reason=?, version=version+1
                            where id=? and version=? and revocada_en is null and terminal_id is null
                            and terminal_binding_id is null and ultima_actividad_en=?
                            """, Timestamp.from(now), reason, id, version,
                            Timestamp.from(Instant.parse((String) previous.get("ultimaActividadEn"))));
                    if (changed != 1) fail("SESSION_CHANGED");
                    var after = new LinkedHashMap<>(previous);
                    after.put("revocadaEn", now.toString());
                    after.put("revokeReason", reason);
                    after.put("version", Math.addExact(version, 1));
                    var audit = new LinkedHashMap<String, Object>();
                    audit.put("origin", "OFFLINE_TECHNICAL_CLI");
                    audit.put("actor", scope.get("actor"));
                    audit.put("databaseActor", context.get("databaseActor"));
                    audit.put("processId", ProcessHandle.current().pid());
                    audit.put("target", context);
                    audit.put("reason", request.reason());
                    audit.put("confirmationSha256", digest);
                    audit.put("selectedSessionIds", request.sessions());
                    audit.put("idleTimeoutSeconds", IDLE_TIMEOUT.toSeconds());
                    audit.put("before", previous);
                    audit.put("after", after);
                    UUID auditId = UUID.randomUUID();
                    if (update(connection, """
                            insert into auditoria(id,tienda_id,usuario_id,terminal_id,event,result,datos,creada_en,version)
                            values (?,?,null,null,?,'EXITO',cast(? as jsonb),?,0)
                            """, auditId, request.store(), EVENT, JSON.writeValueAsString(audit), Timestamp.from(now)) != 1)
                        fail("AUDIT_FAILED");
                    auditIds.add(auditId);
                }
                connection.commit();
            } else connection.rollback();
            transactionFinished = true;
            var result = new LinkedHashMap<String, Object>(scope);
            result.put("mode", request.apply() ? "APPLIED" : "DRY_RUN");
            result.put("checkedAt", now.toString());
            result.put("confirmationSha256", digest);
            result.put("auditIds", auditIds);
            result.put("revokedCount", request.apply() ? before.size() : 0);
            return result;
        } catch (SQLException | RuntimeException e) {
            try { connection.rollback(); transactionFinished = true; }
            catch (SQLException rollback) { e.addSuppressed(rollback); }
            throw e;
        } finally {
            // setAutoCommit(true) may commit an outstanding transaction. Never do that
            // after a failed rollback; the owning CLI must close the connection instead.
            if (transactionFinished) {
                connection.setAutoCommit(true);
                connection.setReadOnly(originalReadOnly);
            }
        }
    }

    private Map<String, Object> target(Connection connection, OrphanBootstrapSessionRequest request, int schema)
            throws SQLException {
        if (number(connection, "select count(*) from empresa") != 1
                || number(connection, "select count(*) from tienda") != 1
                || number(connection, "select count(*) from instalacion") != 1
                || number(connection, "select count(*) from licencia where activa") != 1) fail("TARGET_AMBIGUOUS");
        try (var query = connection.prepareStatement("""
                select e.id,t.id,i.id,l.id,l.version,l.importada_en,
                    l.import_metadata->>'saasCompanyId',l.import_metadata->>'saasStoreId',
                    current_database(),current_schema(),session_user,current_user,
                    inet_server_addr()::text,inet_server_port()
                from tienda t join empresa e on e.id=t.empresa_id
                join licencia l on l.tienda_id=t.id and l.activa
                join instalacion i on i.id=l.instalacion_id
                where e.id=? and t.id=? and l.import_result='ACEPTADA'
                  and l.import_metadata->>'source'='SAAS_LINK'
                  and l.import_metadata->>'saasCompanyId'=? and l.import_metadata->>'saasStoreId'=?
                """)) {
            bind(query, request.company(), request.store(), request.saasCompany().toString(), request.saasStore().toString());
            try (var row = query.executeQuery()) {
                if (!row.next()) { fail("TARGET_IDENTITY_MISMATCH"); }
                var target = new LinkedHashMap<String, Object>();
                target.put("companyId", row.getString(1)); target.put("storeId", row.getString(2));
                target.put("installationId", row.getString(3)); target.put("licenseId", row.getString(4));
                target.put("licenseVersion", row.getLong(5)); target.put("licenseImportedAt", row.getTimestamp(6).toInstant().toString());
                target.put("saasCompanyId", row.getString(7)); target.put("saasStoreId", row.getString(8));
                target.put("database", row.getString(9)); target.put("schema", row.getString(10));
                target.put("databaseActor", Map.of("sessionUser", row.getString(11), "currentUser", row.getString(12)));
                target.put("serverAddress", row.getString(13)); target.put("serverPort", row.getInt(14));
                target.put("schemaVersion", schema);
                if (row.next()) fail("TARGET_AMBIGUOUS");
                return target;
            }
        }
    }

    private Map<String, Object> session(Connection connection, UUID id, Instant now) throws SQLException {
        try (var query = connection.prepareStatement("""
                select s.id,s.usuario_id,s.creada_en,s.ultima_actividad_en,s.version,u.rol_id,u.version,r.version
                from sesion s join usuario u on u.id=s.usuario_id join rol r on r.id=u.rol_id
                where s.id=? and s.revocada_en is null and s.revocada_por_usuario_id is null and s.revoke_reason is null
                and s.terminal_id is null and s.terminal_binding_id is null
                and u.nombre='ADMIN' and u.protegido and u.activo and u.tienda_id is null
                and r.nombre='ADMIN' and r.protegido and r.tienda_id is null
                and s.ultima_actividad_en >= s.creada_en and s.ultima_actividad_en <= ?
                """)) {
            bind(query, id, Timestamp.from(now.minus(IDLE_TIMEOUT)));
            try (var row = query.executeQuery()) {
                if (!row.next()) fail("SESSION_NOT_ELIGIBLE");
                var before = new LinkedHashMap<String, Object>();
                before.put("id", row.getString(1)); before.put("usuarioId", row.getString(2));
                before.put("creadaEn", row.getTimestamp(3).toInstant().toString());
                before.put("ultimaActividadEn", row.getTimestamp(4).toInstant().toString());
                before.put("version", row.getLong(5)); before.put("roleId", row.getString(6));
                before.put("userVersion", row.getLong(7)); before.put("roleVersion", row.getLong(8));
                before.put("terminalId", null); before.put("terminalBindingId", null);
                before.put("revocadaEn", null); before.put("revocadaPorUsuarioId", null); before.put("revokeReason", null);
                return before;
            }
        }
    }

    static String digest(Map<String, Object> scope) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(JSON.writeValueAsString(scope).getBytes(StandardCharsets.UTF_8))); }
        catch (java.security.NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }

    private static long number(Connection connection, String sql, Object... values) throws SQLException {
        try (var query = connection.prepareStatement(sql)) {
            bind(query, values);
            try (var row = query.executeQuery()) { if (!row.next()) fail("CHECK_FAILED"); return row.getLong(1); }
        }
    }

    private static int update(Connection connection, String sql, Object... values) throws SQLException {
        try (var query = connection.prepareStatement(sql)) { bind(query, values); return query.executeUpdate(); }
    }

    private static void bind(java.sql.PreparedStatement query, Object... values) throws SQLException {
        for (int i = 0; i < values.length; i++) query.setObject(i + 1, values[i]);
    }

    private static void executeSql(Connection connection, String sql) throws SQLException {
        try (var query = connection.createStatement()) { query.execute(sql); }
    }

    private static void fail(String reason) { throw new IllegalStateException("BOOTSTRAP_SESSION_" + reason); }
}
