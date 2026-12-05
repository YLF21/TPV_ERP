package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;
import static com.tpverp.tools.migration.MigrationImportSql.update;

import com.tpverp.tools.migration.preflight.TargetSchemaContract;
import java.sql.Connection;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class DesktopBootstrapPreflightPostgreSqlTest {
    @Test void rejectsAnOldSchemaOrAReintroducedNotNullConstraint() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport("309"); var connection = database.connection()) {
            var inspector = new com.tpverp.tools.migration.postgres.TargetDatabaseInspector();
            assertTrue(inspector.inspect(connection, UUID.randomUUID(), UUID.randomUUID(), 310).missingRequiredObjects() >= 5);
        }
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection()) {
            var inspector = new com.tpverp.tools.migration.postgres.TargetDatabaseInspector();
            update(connection, "alter table cliente alter column tipo_documento set not null");
            assertEquals(1, inspector.inspect(connection, UUID.randomUUID(), UUID.randomUUID(), 310).missingRequiredObjects());
        }
    }

    @Test void rejectsDisabledOrWrongTableProtectionTriggers() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID();
            DesktopImportPostgreSqlTest.initializeStore(connection, company, store);
            var inspector = new com.tpverp.tools.migration.postgres.TargetDatabaseInspector();
            assertEquals(0, inspector.inspect(connection, company, store, 310).missingRequiredObjects());
            update(connection, "alter table documento disable trigger documento_historico_inmutable");
            assertEquals(1, inspector.inspect(connection, company, store, 310).missingRequiredObjects());
            update(connection, "alter table documento enable trigger documento_historico_inmutable");
            assertEquals(0, inspector.inspect(connection, company, store, 310).missingRequiredObjects());
            update(connection, "alter trigger documento_historico_inmutable on documento rename to protection_renamed_for_test");
            update(connection, """
                    create trigger documento_historico_inmutable before update on tienda
                    for each row execute function proteger_documento_historico()
                    """);
            assertEquals(1, inspector.inspect(connection, company, store, 310).missingRequiredObjects());
        }
    }

    @Test void permitsOnlyTheUnmodifiedUnusedOpenPriceBootstrapAndPreservesIt() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), product = UUID.randomUUID();
            DesktopImportPostgreSqlTest.initializeStore(connection,company,store);
            update(connection,"""
                    insert into producto(id,tienda_id,familia_id,impuesto_id,nombre,precio_compra,
                        impuestos_incluidos,product_type,discount_type,price_use_mode,activo)
                    select ?,?,f.id,t.id,'ARTÍCULO VARIOS',0,true,'SERVICE','NORMAL','NORMAL',true
                    from familia f join impuesto_tienda t on t.tienda_id=f.tienda_id
                    where f.tienda_id=? and f.predeterminada and t.predeterminado
                    """,product,store,store);
            update(connection,"insert into producto_identificador(id,tienda_id,producto_id,tipo,valor) values (?,?,?,'CODIGO','0')",
                    UUID.randomUUID(),store,product);
            update(connection,"insert into producto_precio(id,producto_id,tarifa,importe) values (?,?,'VENTA',0)",UUID.randomUUID(),product);
            assertEquals(0,products(connection,store));
            connection.setAutoCommit(false);
            for (String mutation : java.util.List.of(
                    "update producto set version=1", "update producto set nombre='Otro'",
                    "update producto set package_quantity=null", "update producto set oferta_activa=true",
                    "update producto set comments='Datos del usuario'", "update producto_precio set importe=1",
                    "update producto set quantity_pricing='{}'::jsonb",
                    "update producto_identificador set valor='X'")) {
                update(connection,mutation);
                assertEquals(1,products(connection,store),mutation);
                connection.rollback();
            }
            update(connection,"insert into existencia(id,producto_id,almacen_id,cantidad) values (?,?,?,0)",UUID.randomUUID(),product,store);
            assertEquals(1,products(connection,store)); connection.rollback();
            update(connection,"""
                    insert into producto_historial_comercial(producto_id,tienda_id,source,source_id,snapshot)
                    values (?,?,'OFFER',?,'{}'::jsonb)
                    """, product,store,product);
            assertEquals(1,products(connection,store)); connection.rollback();
            assertEquals(1,DesktopImportPostgreSqlTest.scalar(connection,"select count(*) from producto"));
            assertEquals(0,products(connection,store));
        }
    }

    @Test void countsDraftTransfersAndReplenishmentEvenWithoutStockMovements() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), destination = UUID.randomUUID();
            UUID role = UUID.randomUUID(), user = UUID.randomUUID(), product = UUID.randomUUID();
            DesktopImportPostgreSqlTest.initializeStore(connection,company,store);
            update(connection,"insert into almacen(id,tienda_id,nombre) values (?,?, 'DESTINO')", destination,store);
            update(connection,"insert into rol(id,tienda_id,nombre) values (?,?,'TEST')",role,store);
            update(connection,"""
                    insert into usuario(id,tienda_id,nombre,user_name,password_hash,rol_id)
                    values (?,?,'TEST','Test','test-only',?)
                    """,user,store,role);
            update(connection,"""
                    insert into traspaso_almacen(id,tienda_id,almacen_origen_id,almacen_destino_id,
                        estado,creado_por,creado_en,fecha)
                    values (?,?,?,?,'DRAFT',?,current_timestamp,current_date)
                    """,UUID.randomUUID(),store,store,destination,user);
            update(connection,"""
                    insert into producto(id,tienda_id,familia_id,impuesto_id,nombre,precio_compra)
                    select ?,?,f.id,t.id,'TEST',0 from familia f join impuesto_tienda t on t.tienda_id=f.tienda_id
                    where f.tienda_id=? and f.predeterminada and t.predeterminado
                    """,product,store,store);
            update(connection,"""
                    insert into replenishment_request(id,store_id,product_id,warehouse_id,quantity,reason)
                    values (?,?,?,?,1,'Test')
                    """,UUID.randomUUID(),store,product,store);
            assertEquals(1,operationalCount(connection,store,"TRASPASOS_ALMACEN"));
            assertEquals(1,operationalCount(connection,store,"SOLICITUDES_REPOSICION"));
            assertEquals(0,operationalCount(connection,UUID.randomUUID(),"TRASPASOS_ALMACEN"));
            assertEquals(0,operationalCount(connection,UUID.randomUUID(),"SOLICITUDES_REPOSICION"));
            assertEquals(0,DesktopImportPostgreSqlTest.scalar(connection,"select count(*) from movimiento_stock"));
        }
    }

    private static long products(Connection connection,UUID store) throws Exception {
        return operationalCount(connection,store,"PRODUCTOS");
    }

    private static long operationalCount(Connection connection,UUID store,String code) throws Exception {
        String sql = TargetSchemaContract.operationalQueries().stream().filter(q -> q.code().equals(code)).findFirst().orElseThrow().sql();
        try (var statement = connection.prepareStatement(sql)) {
            statement.setObject(1,store);
            try (var rows = statement.executeQuery()) { assertTrue(rows.next()); return rows.getLong(1); }
        }
    }
}
