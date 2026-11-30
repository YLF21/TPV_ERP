package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.tpverp.backend.persistence.FlywayPostgreSqlConfiguration;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** Opt-in PostgreSQL regression: only uniquely named test schemas are created or removed. */
class HistoricalImportSearchPathPostgreSqlTest {
    @ParameterizedTest
    @ValueSource(strings = {"fresh", "target307", "installed309"})
    void repairsNewAndPreviouslyMigratedSchemasWithoutChangingVersionedMigrations(String route) throws Exception {
        String url = System.getenv("TPV_ERP_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "Requires an explicitly configured test database");
        String user = System.getenv("TPV_ERP_TEST_DB_USER");
        String password = System.getenv("TPV_ERP_TEST_DB_PASSWORD");
        String schema = "history_path_" + UUID.randomUUID().toString().replace("-", "");
        try {
            if (route.equals("target307")) {
                migrate(url, user, password, schema, "307", false);
                try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement();
                     var rows = sql.executeQuery("select count(*) from pg_proc p join pg_namespace n on n.oid=p.pronamespace "
                             + "where n.nspname='" + schema + "' and p.proname='exigir_contexto_importacion'")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isZero();
                }
                migrate(url, user, password, schema, "308", false);
                assertPinnedFunctions(url, user, password, schema);
            } else if (route.equals("installed309")) {
                // Reproduce an existing installation created before the SQL callback shipped.
                migrate(url, user, password, schema, "309", true);
                try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement();
                     var rows = sql.executeQuery("select proconfig is null from pg_proc p join pg_namespace n on n.oid=p.pronamespace "
                             + "where n.nspname='" + schema + "' and p.proname='rechazar_efecto_documento_importado'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getBoolean(1)).isTrue();
                }
                try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement()) {
                    sql.execute("alter function " + schema + ".rechazar_efecto_documento_importado() set work_mem to '1MB'");
                }
            }
            var result = migrate(url, user, password, schema, "309", false);
            if (route.equals("installed309")) assertThat(result).isZero();
            assertPinnedFunctions(url, user, password, schema);
            String catalogBefore = functionCatalogState(url, user, password, schema);
            assertThat(migrate(url, user, password, schema, "309", false)).isZero();
            assertThat(functionCatalogState(url, user, password, schema)).isEqualTo(catalogBefore);
            assertPinnedFunctions(url, user, password, schema);
            if (route.equals("installed309")) {
                try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement();
                     var rows = sql.executeQuery("select proconfig @> array['work_mem=1MB'] from pg_proc p "
                             + "join pg_namespace n on n.oid=p.pronamespace where n.nspname='" + schema
                             + "' and p.proname='rechazar_efecto_documento_importado'")) {
                    assertThat(rows.next()).isTrue();
                    assertThat(rows.getBoolean(1)).isTrue();
                }
            }
            exerciseGuards(url, user, password, schema);
        } finally {
            try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement()) {
                sql.execute("drop schema if exists " + schema + " cascade");
            }
        }
    }

    private static int migrate(String url, String user, String password, String schema, String target, boolean skipCallbacks) {
        var flyway = FlywayPostgreSqlConfiguration.disableTransactionalLock(Flyway.configure())
                .dataSource(url, user, password).schemas(schema).defaultSchema(schema).createSchemas(true)
                .target(target).skipDefaultCallbacks(skipCallbacks).load();
        var result = flyway.migrate();
        flyway.validate(); // Existing V308/V309 checksums remain valid on every route.
        return result.migrationsExecuted;
    }

    private static void assertPinnedFunctions(String url, String user, String password, String schema) throws SQLException {
        try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement();
             var rows = sql.executeQuery("""
                 select p.proconfig from pg_proc p join pg_namespace n on n.oid=p.pronamespace
                 where n.nspname='%s' and p.proname in (
                     'exigir_contexto_importacion','validar_identificador_producto_cruzado',
                     'proteger_documento_historico','proteger_documento_apertura','proteger_linea_historica',
                     'proteger_relacion_historica','rechazar_efecto_documento_importado',
                     'proteger_pago_historico','proteger_manifest_migracion')
                 """.formatted(schema))) {
            int count = 0;
            while (rows.next()) {
                assertThat((String[]) rows.getArray(1).getArray())
                        .contains("search_path=pg_catalog, " + schema + ", pg_temp");
                count++;
            }
            assertThat(count).isEqualTo(9);
        }
    }

    private static String functionCatalogState(String url, String user, String password, String schema) throws SQLException {
        try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement();
             var rows = sql.executeQuery("select string_agg(p.oid::text || ':' || p.xmin::text || ':' || coalesce(p.proconfig::text,''), ',' order by p.oid) "
                     + "from pg_proc p join pg_namespace n on n.oid=p.pronamespace where n.nspname='" + schema + "'")) {
            rows.next();
            return rows.getString(1);
        }
    }

    private static void exerciseGuards(String url, String user, String password, String schema) throws SQLException {
        UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
        UUID document = UUID.randomUUID(), installation = UUID.randomUUID(), chain = UUID.randomUUID(), record = UUID.randomUUID();
        try (var db = DriverManager.getConnection(url, user, password); var sql = db.createStatement()) {
            db.setAutoCommit(false);
            try {
                sql.execute("set local search_path to " + schema);
                sql.execute("""
                    insert into empresa(id,tax_id,razon_social,domicilio_fiscal)
                    values ('%s','T12345678','Test','{"linea1":"x","ciudad":"x","codigoPostal":"1","provincia":"x","pais":"ES"}');
                    insert into tienda(id,empresa_id,nombre,direccion,address_normalized_hash,timezone,moneda,locale,codigo_tienda)
                    values ('%s','%s','Test','{"linea1":"x","ciudad":"x","codigoPostal":"1","provincia":"x","pais":"ES"}',
                        'test','Atlantic/Canary','EUR','es-ES','001');
                    insert into instalacion(id,referencia,public_key,creada_en,demo_hasta)
                    values ('%s','PATH-TEST','key',now(),now()+interval '720 hours');
                    insert into cadena_fiscal(id,empresa_id,instalacion_id,ultima_secuencia,actualizada_en)
                    values ('%s','%s','%s',0,now());
                    create temporary table migracion_origen(id uuid,empresa_id uuid,tienda_id uuid,estado text) on commit drop;
                    insert into pg_temp.migracion_origen values ('%s','%s','%s','INICIADA');
                    """.formatted(company, store, company, installation, chain, company, installation, migration, company, store));
                // Match isolated-schema fiscal callers: table references are qualified,
                // and the caller's path does not include the ERP schema.
                sql.execute("set local search_path to pg_catalog");
                sql.execute("""
                    insert into %s.documento(id,tienda_id,tipo,estado,fecha,creado_en,total,base_total,impuesto_total,origen_externo)
                    values ('%s','%s','TICKET','HISTORICO','2020-01-02',now(),12.123456789,null,null,
                        '{"migracion_id":"%s","empresa_id":"%s","categoria":"VENTA","tabla":"ticket","id":"%s",
                          "anulado":false,"incluir_en_agregados":true,"sha256":"%s","fuente":{}}')
                    """.formatted(schema, document, store, migration, company, document, "A".repeat(64)));
                reject(db, sql, "insert into " + schema + ".registro_fiscal(id,documento_id) values ('" + UUID.randomUUID() + "','" + document + "')",
                        "IMPORTED_DOCUMENT_NOT_OPERATIONAL");
                reject(db, sql, "insert into " + schema + ".movimiento_stock(id,documento_id) values ('" + UUID.randomUUID() + "','" + document + "')",
                        "IMPORTED_DOCUMENT_NOT_OPERATIONAL");
                reject(db, sql, "insert into " + schema + ".movimiento_caja(id,documento_id) values ('" + UUID.randomUUID() + "','" + document + "')",
                        "HISTORICAL_DOCUMENT_NOT_PAYABLE");
                // A real native fiscal event (not a synthetic trigger probe) must still succeed.
                sql.execute("""
                    insert into %s.registro_fiscal(id,cadena_id,empresa_id,instalacion_id,tienda_id,secuencia,
                        operacion,tipo_documento_fiscal,serie_numero,fecha_expedicion,generado_en,zona_horaria,nif_emisor,
                        cuota_total,importe_total,huella,hash_snapshot,snapshot,version_formato,version_algoritmo,version_aplicacion)
                    values ('%s','%s','%s','%s','%s',1,'ALTA','F1','F-1',current_date,now(),'Atlantic/Canary',
                        'B12345674',2.10,12.10,'%s','%s','{}','1','SHA-256','1');
                    update %s.cadena_fiscal set ultimo_registro_id='%s',ultima_huella='%s',ultima_secuencia=1 where id='%s';
                    set constraints all immediate;
                    """.formatted(schema, record, chain, company, installation, store, "B".repeat(64), "C".repeat(64),
                            schema, record, "B".repeat(64), chain));
                try (var rows = sql.executeQuery("select count(*) from " + schema + ".registro_fiscal")) {
                    rows.next();
                    assertThat(rows.getInt(1)).isEqualTo(1);
                }
            } finally {
                db.rollback();
            }
        }
    }

    private static void reject(Connection db, Statement sql, String query, String message) throws SQLException {
        var savepoint = db.setSavepoint();
        assertThatThrownBy(() -> sql.execute(query)).isInstanceOf(SQLException.class).hasMessageContaining(message);
        db.rollback(savepoint);
    }
}
