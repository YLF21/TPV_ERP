package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.MigrationImportSql.update;
import static org.junit.jupiter.api.Assertions.*;
import java.sql.Connection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

class OrphanBootstrapSessionPostgreSqlTest {
    @ParameterizedTest @ValueSource(strings = {"308", "309", "310"})
    void dryRunIsReadOnlyAndApplyIsSelectiveAuditedAndNonImpersonating(String schema) throws Exception {
        try (var fixture = new Fixture(schema)) {
            var before = fixture.dry();
            assertEquals(0L, fixture.count("select count(*) from auditoria"));
            assertEquals(0L, fixture.count("select count(*) from sesion where revocada_en is not null"));
            assertEquals(before.get("confirmationSha256"), fixture.dry().get("confirmationSha256"));
            var result = fixture.apply(before);
            assertEquals(2, result.get("revokedCount"));
            assertEquals(2L, fixture.count("select count(*) from sesion where revocada_en is not null and version=1 and revocada_por_usuario_id is null"));
            assertEquals(1L, fixture.count("select count(*) from sesion where revocada_en is null and version=0"));
            assertEquals(3L, fixture.count("select count(*) from sesion where token_hash like 'SYNTHETIC-NON-LOGIN-%'"));
            assertEquals(1L, fixture.count("select count(*) from usuario where password_hash='SYNTHETIC-NON-LOGIN' and version=0"));
            assertEquals(2L, fixture.count("""
                    select count(*) from auditoria where event='BOOTSTRAP_ORPHAN_SESSION_REVOKED' and result='EXITO'
                    and usuario_id is null and terminal_id is null and datos->'actor'->>'declaredIdentity'='tech-42'
                    and datos->'actor'->>'osUser'='test-os-user' and datos->'before'->>'version'='0'
                    and datos->'after'->>'version'='1' and datos->'after'->>'revocadaEn' is not null
                    and datos->'before'->>'revocadaEn' is null and datos->'databaseActor'->>'sessionUser' is not null
                    """));
            try (var query = fixture.connection.createStatement(); var rows = query.executeQuery("select datos::text from auditoria")) {
                while (rows.next()) assertFalse(rows.getString(1).contains("token_hash"));
            }
            fixture.reject("SESSION_NOT_ELIGIBLE", () -> fixture.apply(before));
        }
    }

    @Test void recentActivityOfAnySessionBlocksEvenIfCreationWasOld() throws Exception {
        try (var fixture = new Fixture("309")) {
            update(fixture.connection, "update sesion set ultima_actividad_en=current_timestamp-interval '1 hour' where id=?", fixture.unselected);
            fixture.reject("RECENT_SESSION_ACTIVITY", fixture::dry);
            assertEquals(0L, fixture.count("select count(*) from sesion where revocada_en is not null"));
            update(fixture.connection, "update sesion set ultima_actividad_en=current_timestamp-interval '13 hours' where id=?", fixture.unselected);
            assertNotNull(fixture.dry().get("confirmationSha256"));
        }
    }

    @Test void rejectsChangedConfirmationAndUnauthorizedSessionShapes() throws Exception {
        try (var fixture = new Fixture("309")) {
            var preview = fixture.dry();
            update(fixture.connection, "update sesion set ultima_actividad_en=ultima_actividad_en+interval '1 minute' where id=?", fixture.first);
            fixture.reject("CONFIRMATION_CHANGED", () -> fixture.apply(preview));
            update(fixture.connection, "update sesion set terminal_binding_id=? where id=?", UUID.randomUUID(), fixture.first);
            fixture.reject("SESSION_NOT_ELIGIBLE", fixture::dry);
            update(fixture.connection, "update sesion set terminal_binding_id=null where id=?", fixture.first);
            UUID terminal = UUID.randomUUID();
            update(fixture.connection, "insert into terminal(id,tienda_id,nombre,tipo,credential_hash) values (?,?,'TEST','TERMINAL_VENTA','SYNTHETIC')", terminal, fixture.store);
            update(fixture.connection, "update sesion set terminal_id=? where id=?", terminal, fixture.first);
            fixture.reject("SESSION_NOT_ELIGIBLE", fixture::dry);
            update(fixture.connection, "update sesion set terminal_id=null where id=?", fixture.first);
            update(fixture.connection, "update usuario set activo=false where id=?", fixture.user);
            fixture.reject("SESSION_NOT_ELIGIBLE", fixture::dry);
            update(fixture.connection, "update usuario set activo=true,tienda_id=? where id=?", fixture.store, fixture.user);
            fixture.reject("GLOBAL_ADMIN_AMBIGUOUS", fixture::dry);
            assertEquals(0L, fixture.count("select count(*) from auditoria"));
        }
    }

    @Test void validatesExactSaasLocalIdentitiesAndNeverUsesDisplayNames() throws Exception {
        try (var fixture = new Fixture("309")) {
            var request = fixture.request(false, null);
            var wrongSaas = new OrphanBootstrapSessionRequest(request.company(), request.store(), request.saasCompany(), UUID.randomUUID(),
                    request.sessions(), request.actor(), request.reason(), false, null);
            fixture.reject("TARGET_IDENTITY_MISMATCH", () -> fixture.execute(wrongSaas));
            var wrongLocal = new OrphanBootstrapSessionRequest(UUID.randomUUID(), request.store(), request.saasCompany(), request.saasStore(),
                    request.sessions(), request.actor(), request.reason(), false, null);
            fixture.reject("TARGET_IDENTITY_MISMATCH", () -> fixture.execute(wrongLocal));
            update(fixture.connection, "update tienda set nombre='Arbitrary display name',saas_internal_code=null");
            assertNotNull(fixture.dry());
            UUID otherCompany = UUID.randomUUID(), otherStore = UUID.randomUUID();
            DesktopImportPostgreSqlTest.initializeStore(fixture.connection, otherCompany, otherStore);
            fixture.reject("TARGET_AMBIGUOUS", fixture::dry);
        }
    }

    @Test void auditFailureRollsBackEverySelectedSessionNotOnlyTheFailingOne() throws Exception {
        try (var fixture = new Fixture("309")) {
            var preview = fixture.dry();
            update(fixture.connection, """
                    create function reject_second_test_audit() returns trigger language plpgsql as $$
                    begin
                        if (select count(*) from auditoria where event='BOOTSTRAP_ORPHAN_SESSION_REVOKED')>0 then
                            raise exception 'SYNTHETIC_AUDIT_FAILURE';
                        end if;
                        return new;
                    end $$
                    """);
            update(fixture.connection, "create trigger test_audit_failure before insert on auditoria for each row execute function reject_second_test_audit()");
            assertThrows(java.sql.SQLException.class, () -> fixture.apply(preview));
            assertEquals(0L, fixture.count("select count(*) from sesion where revocada_en is not null or version<>0"));
            assertEquals(0L, fixture.count("select count(*) from auditoria"));
        }
    }

    @Test void otherConnectionAndConcurrentSessionWriteFailClosed() throws Exception {
        try (var fixture = new Fixture("309")) {
            var preview = fixture.dry();
            try (var other = fixture.database.connection()) {
                fixture.reject("OTHER_DATABASE_CLIENTS", fixture::dry);
                other.setAutoCommit(false);
                update(other, "update sesion set ultima_actividad_en=current_timestamp where id=?", fixture.first);
                assertThrows(java.sql.SQLException.class, () -> fixture.apply(preview));
                other.rollback();
            }
            assertEquals(0L, fixture.count("select count(*) from sesion where revocada_en is not null"));
            assertEquals(preview.get("confirmationSha256"), fixture.dry().get("confirmationSha256"));
        }
    }

    private static final class Fixture implements AutoCloseable {
        final DesktopImportPostgreSqlTestSupport database;
        final Connection connection;
        final UUID company=UUID.randomUUID(), store=UUID.randomUUID(), saasCompany=UUID.randomUUID(), saasStore=UUID.randomUUID();
        final UUID user=UUID.randomUUID(), first=UUID.randomUUID(), second=UUID.randomUUID(), unselected=UUID.randomUUID();
        Fixture(String version) throws Exception {
            database = new DesktopImportPostgreSqlTestSupport(version); connection = database.connection();
            try {
                DesktopImportPostgreSqlTest.initializeStore(connection, company, store);
                UUID installation=UUID.randomUUID(), role=UUID.randomUUID();
                update(connection, """
                        insert into instalacion(id,referencia,public_key,creada_en,demo_hasta)
                        values (?,'TEST','SYNTHETIC',current_timestamp,current_timestamp+interval '720 hours')
                        """, installation);
                update(connection, "insert into rol(id,nombre,protegido) values (?,'ADMIN',true)", role);
                update(connection, "insert into usuario(id,nombre,user_name,password_hash,rol_id,protegido) values (?,'ADMIN','ADMIN','SYNTHETIC-NON-LOGIN',?,true)", user, role);
                String metadata=JsonMapper.builder().build().writeValueAsString(Map.of("source", "SAAS_LINK",
                        "saasCompanyId", saasCompany.toString(), "saasStoreId", saasStore.toString()));
                update(connection, """
                        insert into licencia(id,tienda_id,instalacion_id,referencia,valida_desde,valida_hasta,max_windows,max_pda,
                        blob_original,hash,format_version,importada_en,import_metadata,import_result,activa,ultima_validacion_saas)
                        values (?,?,?,'TEST-LICENSE',current_timestamp,current_timestamp+interval '1 day',1,0,
                        'SYNTHETIC','SYNTHETIC',1,current_timestamp,cast(? as jsonb),'ACEPTADA',true,current_timestamp)
                        """, UUID.randomUUID(), store, installation, metadata);
                for (UUID id : List.of(first, second, unselected)) update(connection, """
                        insert into sesion(id,usuario_id,token_hash,creada_en,ultima_actividad_en)
                        values (?,?,?,current_timestamp-interval '3 days',current_timestamp-interval '2 days')
                        """, id, user, "SYNTHETIC-NON-LOGIN-"+id);
            } catch (Exception e) { close(); throw e; }
        }
        OrphanBootstrapSessionRequest request(boolean apply, String digest) {
            return new OrphanBootstrapSessionRequest(company, store, saasCompany, saasStore,
                    List.of(first, second).stream().sorted().toList(), "tech-42", "Approved INC-42 onboarding closure", apply, digest);
        }
        Map<String,Object> execute(OrphanBootstrapSessionRequest request) throws Exception {
            return new OrphanBootstrapSessionCloser().execute(connection, request, "test-os-user");
        }
        Map<String,Object> dry() throws Exception { return execute(request(false, null)); }
        Map<String,Object> apply(Map<String,Object> preview) throws Exception { return execute(request(true, (String)preview.get("confirmationSha256"))); }
        long count(String sql) throws Exception {
            try (var statement=connection.createStatement();var row=statement.executeQuery(sql)) { row.next(); return row.getLong(1); }
        }
        void reject(String reason, org.junit.jupiter.api.function.Executable action) {
            assertEquals("BOOTSTRAP_SESSION_"+reason, assertThrows(IllegalStateException.class, action).getMessage());
        }
        @Override public void close() throws Exception { connection.close(); database.close(); }
    }
}
