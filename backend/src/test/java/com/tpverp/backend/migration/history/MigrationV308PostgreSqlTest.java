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
import org.junit.jupiter.api.Test;

/** Opt-in only. Uses a uniquely named schema, never an existing ERP installation. */
class MigrationV308PostgreSqlTest {
    @Test void conservesExactRowsAndBlocksMutationSideEffectsAndLateAppends() throws Exception {
        String url = System.getenv("TPV_ERP_TEST_DB_URL");
        assumeTrue(url != null && !url.isBlank(), "Requires an explicitly configured test database");
        String user = System.getenv("TPV_ERP_TEST_DB_USER");
        String password = System.getenv("TPV_ERP_TEST_DB_PASSWORD");
        String schema = "migration_v308_" + UUID.randomUUID().toString().replace("-", "");
        UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID(), document = UUID.randomUUID();
        try {
            FlywayPostgreSqlConfiguration.disableTransactionalLock(Flyway.configure())
                    .dataSource(url,user,password).schemas(schema).defaultSchema(schema).createSchemas(true)
                    .target("308").load().migrate();
            try (var connection = DriverManager.getConnection(url,user,password); var statement = connection.createStatement()) {
                statement.execute("set search_path to " + schema + ", public");
                try (var constraints = statement.executeQuery("""
                        select conname, pg_get_constraintdef(oid) as definition from pg_constraint
                        where conrelid = 'documento_linea'::regclass and conname in
                            ('ck_documento_linea_promocion_motor_version','ck_documento_linea_tipo_linea',
                             'ck_documento_linea_precio_cantidad_snapshot')
                        """)) {
                    int count = 0;
                    while (constraints.next()) {
                        count++;
                        String definition = constraints.getString("definition");
                        if (constraints.getString("conname").equals("ck_documento_linea_promocion_motor_version")) {
                            assertThat(definition).contains("2", "3", "precio_cantidad_snapshot", "PRODUCT", "QUANTITY_PRICE");
                        }
                    }
                    assertThat(count).isEqualTo(3);
                }
                connection.setAutoCommit(false);
                statement.execute("""
                    insert into empresa(id,tax_id,razon_social,domicilio_fiscal)
                    values ('%s','T12345678','Test','{"linea1":"x","ciudad":"x","codigoPostal":"1","provincia":"x","pais":"ES"}');
                    insert into tienda(id,empresa_id,nombre,direccion,address_normalized_hash,timezone,moneda,locale,codigo_tienda)
                    values ('%s','%s','Test','{"linea1":"x","ciudad":"x","codigoPostal":"1","provincia":"x","pais":"ES"}',
                        'test','Atlantic/Canary','EUR','es-ES','001');
                    create temporary table migracion_origen(id uuid,empresa_id uuid,tienda_id uuid,estado text) on commit drop;
                    insert into migracion_origen values ('%s','%s','%s','INICIADA');
                    """.formatted(company,store,company,migration,company,store));
                String insert = documentInsert(document,migration,company,store);
                statement.execute(insert);
                UUID line = UUID.randomUUID();
                statement.execute("""
                    insert into documento_linea(id,documento_id,posicion,codigo,nombre,cantidad,precio_unitario,
                        descuento,porcentaje_impuesto,total,base,impuesto,regimen_impuesto,impuestos_incluidos,origen_externo)
                    values ('%s','%s',0,'OLD','Original product',1.23456789,9.87654321,0,0,null,null,null,null,null,
                        '{"migracion_id":"%s","sha256":"%s","fuente":{"REQ":"1.234567"}}');
                    """.formatted(line,document,migration,"A".repeat(64)));
                try(var result = statement.executeQuery("select total from documento where id='" + document + "'")) {
                    result.next(); assertThat(result.getBigDecimal(1)).isEqualByComparingTo("12.1234567890123456789");
                }
                reject(connection,statement,"update documento set total=0 where id='"+document+"'","HISTORICAL_DOCUMENT_IMMUTABLE");
                reject(connection,statement,"delete from documento_linea where id='"+line+"'","HISTORICAL_LINE_IMMUTABLE");
                reject(connection,statement,"insert into registro_fiscal(id,documento_id) values ('"+UUID.randomUUID()+"','"+document+"')","IMPORTED_DOCUMENT_NOT_OPERATIONAL");
                reject(connection,statement,"insert into movimiento_stock(id,documento_id) values ('"+UUID.randomUUID()+"','"+document+"')","IMPORTED_DOCUMENT_NOT_OPERATIONAL");
                reject(connection,statement,"insert into movimiento_caja(id,documento_id) values ('"+UUID.randomUUID()+"','"+document+"')","HISTORICAL_DOCUMENT_NOT_PAYABLE");
                statement.execute("""
                    update tienda set migracion_datos='{"version":1,"id":"%s","empresaId":"%s","tiendaId":"%s","estado":"COMPLETADA"}'
                    where id='%s'
                    """.formatted(migration,company,store,store));
                reject(connection,statement,"update tienda set migracion_datos=null where id='"+store+"'","MIGRATION_MANIFEST_IMMUTABLE");
                reject(connection,statement,documentInsert(UUID.randomUUID(),migration,company,store),"MIGRATION_CONTEXT_MISMATCH");
                connection.rollback();
            }
        } finally {
            try(var connection=DriverManager.getConnection(url,user,password);var statement=connection.createStatement()) {
                statement.execute("drop schema if exists " + schema + " cascade");
            }
        }
    }

    private static String documentInsert(UUID document,UUID migration,UUID company,UUID store) {
        return """
            insert into documento(id,tienda_id,tipo,estado,fecha,creado_en,total,base_total,impuesto_total,origen_externo)
            values ('%s','%s','TICKET','HISTORICO','2020-01-02',now(),12.1234567890123456789,null,null,
                '{"migracion_id":"%s","empresa_id":"%s","categoria":"VENTA","tabla":"ticket","id":"%s",
                  "anulado":false,"incluir_en_agregados":true,"sha256":"%s","fuente":{}}')
            """.formatted(document,store,migration,company,document,"A".repeat(64));
    }

    private static void reject(Connection connection,Statement statement,String sql,String message) throws SQLException {
        var point = connection.setSavepoint();
        assertThatThrownBy(() -> statement.execute(sql)).isInstanceOf(SQLException.class).hasMessageContaining(message);
        connection.rollback(point);
    }
}
