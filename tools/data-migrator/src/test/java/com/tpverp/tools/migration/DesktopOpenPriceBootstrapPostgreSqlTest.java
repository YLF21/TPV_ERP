package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.MigrationImportSql.update;
import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.scalar;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopOpenPriceBootstrapPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test
    @EnabledIfEnvironmentVariable(named="TPV_MIGRATION_BATCH_ADOPTION_TEST", matches="1")
    void adoptsActualSourceZeroBetweenPopulatedCatalogBatches() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            bootstrap(connection, company, store);
            session.open(sourceAcrossBatchBoundary());
            ObjectNode plan = plan(session);
            ((ObjectNode)plan.path("openPriceBootstrap")).put("rowId", "articulo:514");
            var nativeZero = DesktopOpenPriceBootstrap.verifyTarget(connection, store, session, plan);
            var expected = MigrationSourceExpectations.freeze(session, plan);
            connection.setAutoCommit(false);
            DesktopImportPostgreSqlTest.start(connection, migration, company, store,
                    session.sourceSha256(), session.planSha256(plan));
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, null);
            new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
            new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
            assertEquals(579, scalar(connection, "select count(*) from producto"));
            assertEquals(579, scalar(connection, "select count(*) from producto_identificador"));
            assertEquals(579, scalar(connection, "select count(*) from producto_precio"));
            assertEquals(579, scalar(connection, "select count(*) from migracion_correspondencia where entidad_destino='PRODUCTO'"));
            assertEquals(513, scalar(connection,"select reltuples::bigint from pg_class where oid='producto'::regclass"));
            assertEquals(1, scalar(connection, "select count(*) from producto p join impuesto_tienda t on t.id=p.impuesto_id where p.id='"
                    + nativeZero.product() + "' and p.nombre='ARTICULO TEMPORAL' and t.porcentaje=7 and t.predeterminado"));
            assertEquals(1, scalar(connection, "select count(*) from producto_identificador where id='"
                    + nativeZero.identifier() + "' and producto_id='" + nativeZero.product() + "' and valor='0'"));
            assertEquals(1, scalar(connection, "select count(*) from producto_precio where id='"
                    + nativeZero.retailPrice() + "' and producto_id='" + nativeZero.product() + "' and tarifa='VENTA' and importe=0"));
            assertEquals(1, scalar(connection, "select count(*) from existencia where producto_id='"
                    + nativeZero.product() + "' and cantidad=-2031"));
            assertEquals(1, scalar(connection, "select count(*) from documento_linea where producto_id='"
                    + nativeZero.product() + "' and codigo='0' and porcentaje_impuesto=21 and total=24.68"));
            var ledger = new MigrationRunLedger();
            ledger.verifySource(connection, migration, company, store, expected);
            ledger.finish(connection, migration, company, store);
            connection.commit();
            assertEquals(1, scalar(connection, "select count(*) from tienda where migracion_datos->>'estado'='COMPLETADA'"));
        }
    }

    @Test void adoptsOneIdentityReconcilesExistingChildrenAndKeepsNegativeStockAndOriginalHistoricalTax() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            bootstrap(connection, company, store);
            session.open(source(false)); var plan = plan(session);
            var simulation=json.valueToTree(session.simulate(plan,null));
            // This deliberately minimal archive omits unrelated parties/vouchers/loyalty tables.
            // Its selected rows must be clean even though the complete-schema guard stays closed.
            assertEquals(0,simulation.path("counts").path("blocked").asLong(),simulation.toString());
            assertEquals("SOURCE_SCHEMA_INCOMPLETE",simulation.path("issues").get(0).path("code").asText());
            var target = DesktopOpenPriceBootstrap.verifyTarget(connection, store, session, plan);
            var expected = MigrationSourceExpectations.freeze(session, plan);
            connection.setAutoCommit(false);
            for (int attempt = 0; attempt < 2; attempt++) {
                DesktopImportPostgreSqlTest.start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
                new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, null);
                new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
                new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
                assertEquals(1, scalar(connection, "select count(*) from producto"));
                assertEquals(1, scalar(connection, "select count(*) from producto where id='"+target.product()+"' and nombre='ARTICULO TEMPORAL' and product_type='UNIT' and precio_compra=0 and not requires_serial_number"));
                assertEquals(1, scalar(connection, "select count(*) from producto_identificador where id='"+target.identifier()+"' and tipo='CODIGO' and valor='0'"));
                assertEquals(1, scalar(connection, "select count(*) from producto_precio where id='"+target.retailPrice()+"' and tarifa='VENTA' and importe=0"));
                assertEquals(3, scalar(connection, "select count(*) from migracion_correspondencia where entidad_destino in ('PRODUCTO','IDENTIFICADOR_PRODUCTO','PRECIO_PRODUCTO')"));
                assertEquals(1, scalar(connection, "select count(*) from existencia where producto_id='"+target.product()+"' and cantidad=-2031"));
                assertEquals(1, scalar(connection, "select count(*) from producto p join impuesto_tienda t on t.id=p.impuesto_id where t.porcentaje=7 and t.predeterminado"));
                assertEquals(1, scalar(connection, "select count(*) from documento_linea where producto_id='"+target.product()+"' and codigo='0' and cantidad=2 and precio_unitario=12.34 and porcentaje_impuesto=21 and total=24.68 and base=20.40 and impuesto=4.28"));
                assertEquals(1, scalar(connection, "select count(*) from documento where estado='HISTORICO' and total=24.68"));
                assertEquals(0, scalar(connection, "select count(*) from movimiento_stock"));
                assertEquals(0, scalar(connection, "select count(*) from registro_fiscal"));
                var ledger = new MigrationRunLedger(); ledger.verifySource(connection, migration, company, store, expected);
                if (attempt == 0) {
                    assertThrows(IllegalStateException.class, () -> update(connection,
                            "insert into producto_identificador(id,tienda_id,producto_id,tipo,valor) values (?,?,?,'CODIGO','0')",
                            UUID.randomUUID(),store,target.product()));
                    connection.rollback();
                    assertEquals(0, scalar(connection, "select count(*) from existencia"));
                    assertEquals(0, scalar(connection, "select count(*) from documento"));
                    assertEquals(target, DesktopOpenPriceBootstrap.verifyTarget(connection, store, session, plan));
                } else { ledger.finish(connection, migration, company, store); connection.commit(); }
            }
            assertThrows(IllegalArgumentException.class, () -> DesktopOpenPriceBootstrap.verifyTarget(connection, store, session, plan));
            assertThrows(IllegalStateException.class, () -> update(connection, "update documento set total=0 where estado='HISTORICO'"));
            connection.rollback();
        }
    }

    @Test void rejectsTargetMutationWrongTaxMissingDecisionAndOtherBarcodeCollisionBeforePrepare() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(), store=UUID.randomUUID(); bootstrap(connection,company,store);
            session.open(source(false)); var plan=plan(session);
            var inspector=new com.tpverp.tools.migration.postgres.TargetDatabaseInspector();
            try (var gateway=new DesktopMigrationGateway(json,new com.tpverp.tools.migration.config.MigrationProperties(),
                    session,null,inspector,null,null)) {
                gateway.verifyTargetIdentifiers(connection,store,plan,null);
                var absent=plan.deepCopy(); absent.remove("openPriceBootstrap");
                assertEquals("PRODUCT_IDENTIFIER_ALREADY_EXISTS_IN_TARGET", assertThrows(IllegalArgumentException.class,
                        () -> gateway.verifyTargetIdentifiers(connection,store,absent,null)).getMessage());
                connection.setAutoCommit(false);
                for (String mutation:List.of("update producto set version=1", "update producto set nombre='CAMBIADO'",
                        "update producto_precio set importe=1", "update impuesto_tienda set porcentaje=8",
                        "update producto_identificador set valor='OTRO'")) {
                    update(connection,mutation);
                    assertThrows(IllegalArgumentException.class, () -> gateway.verifyTargetIdentifiers(connection,store,plan,null),mutation);
                    connection.rollback();
                }
            }
        }
        try(var session=new DesktopMigrationSession()) {
            session.open(source(true)); var plan=plan(session);
            assertEquals("OPEN_PRICE_BOOTSTRAP_SOURCE_DUPLICATE",assertThrows(IllegalArgumentException.class,
                    () -> DesktopOpenPriceBootstrap.inspect(session,plan)).getMessage());
        }
    }

    @Test void rejectsWrongDecisionAndAnySourcePriceNameUnitOrStockTransformation() throws Exception {
        try(var session=new DesktopMigrationSession()) {
            session.open(source(false)); var plan=plan(session);
            assertTrue(DesktopOpenPriceBootstrap.inspect(session,plan));
            for (String field:List.of("rowId","sourceCode","sourceName","targetTaxPercent")) {
                var invalid=plan.deepCopy(); ((ObjectNode)invalid.path("openPriceBootstrap")).put(field,"WRONG");
                assertThrows(IllegalArgumentException.class, () -> DesktopOpenPriceBootstrap.inspect(session,invalid));
            }
            for (String field:List.of("targetName","targetUnit","targetRetailPrice","targetCostPrice","targetTaxesIncluded")) {
                var invalid=plan.deepCopy(); invalid.withArray("rules").add(json.readTree("""
                        {"id":"change","table":"articulo","type":"FIELD_MAPPING","targetField":"%s","constantValue":"1"}
                        """.formatted(field)));
                assertThrows(IllegalArgumentException.class, () -> DesktopOpenPriceBootstrap.inspect(session,invalid));
            }
            var invalid=plan.deepCopy(); invalid.withArray("rules").add(json.readTree("""
                    {"id":"stock-change","table":"stock","type":"UNIT_FACTOR","factor":"2","quantityFields":["stock"],"priceFields":[]}
                    """));
            assertEquals("OPEN_PRICE_BOOTSTRAP_STOCK_CHANGED",assertThrows(IllegalArgumentException.class,
                    () -> DesktopOpenPriceBootstrap.inspect(session,invalid)).getMessage());
        }
    }

    @Test void worksForAnotherSourceOrdinalNameAndExplicitActualDestinationTax() throws Exception {
        try (var database=new DesktopImportPostgreSqlTestSupport(); var connection=database.connection();
                var session=new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();
            bootstrap(connection,company,store);
            update(connection,"update impuesto_tienda set porcentaje=5 where tienda_id=?",store);
            session.open(source(false,2,"VENTA LIBRE QA")); var plan=plan(session);
            ((ObjectNode)plan.path("openPriceBootstrap")).put("rowId","articulo:2")
                    .put("sourceName","VENTA LIBRE QA").put("targetTaxPercent","5.00");
            var target=DesktopOpenPriceBootstrap.verifyTarget(connection,store,session,plan);
            connection.setAutoCommit(false);
            DesktopImportPostgreSqlTest.start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan));
            new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,null);
            assertEquals(2,scalar(connection,"select count(*) from producto"));
            assertEquals(1,scalar(connection,"select count(*) from producto p join impuesto_tienda t on t.id=p.impuesto_id where p.id='"+target.product()+"' and p.nombre='VENTA LIBRE QA' and t.porcentaje=5 and p.stock_min=2 and p.stock_max=20"));
            assertEquals(2,scalar(connection,"select count(*) from producto_identificador"));
            assertEquals(2,scalar(connection,"select count(*) from producto_precio"));
            connection.rollback();
        }
    }

    private ObjectNode plan(DesktopMigrationSession session) {
        return (ObjectNode)json.readTree("""
                {"version":1,"sourceSha256":"%s","rules":[
                {"id":"tax-inclusion","table":"articulo","type":"FIELD_MAPPING","targetField":"targetTaxesIncluded","constantValue":"true"}],"openPriceBootstrap":
                {"rowId":"articulo:1","sourceCode":"0","sourceName":"ARTICULO TEMPORAL","targetTaxPercent":"7.00"}}
                """.formatted(session.sourceSha256()));
    }

    private static void bootstrap(Connection connection,UUID company,UUID store) throws Exception {
        DesktopGatewayFreshInstallationPostgreSqlTest.initializeFreshInstallation(connection,company,store);
        update(connection,"update impuesto_tienda set porcentaje=7 where tienda_id=?",store);
    }

    private Path source(boolean barcodeCollision) throws Exception {
        return source(barcodeCollision,1,"ARTICULO TEMPORAL");
    }

    private Path sourceAcrossBatchBoundary() throws Exception {
        var tables = new LinkedHashMap<String,List<Map<String,String>>>();
        tables.put("ivatipo", List.of(MasterDataTestFixtures.vatType("01")));
        tables.put("almacen", List.of(MasterDataTestFixtures.warehouse("01")));
        tables.put("articuloclase", List.of(MasterDataTestFixtures.category("10","01")));
        var products = new ArrayList<Map<String,String>>();
        for (int i = 1; i <= 579; i++) {
            if (i == 514) {
                var zero = new LinkedHashMap<>(MasterDataTestFixtures.product("0", "", "0", "10"));
                zero.put("NombreES", "ARTICULO TEMPORAL");
                zero.put("Oferta", "0");
                for (String field : List.copyOf(zero.keySet())) if (field.startsWith("Precio")) zero.put(field, "0.0000");
                products.add(zero);
            } else {
                var product = new LinkedHashMap<>(MasterDataTestFixtures.product("%06d".formatted(i), "", "0", "10"));
                product.put("NombreES", "Articulo " + i);
                product.put("Oferta", "0");
                product.put("PrecioSocio", "0.0000");
                product.put("PrecioMayor", "0.0000");
                product.put("PrecioOferta", "0.0000");
                products.add(product);
            }
        }
        tables.put("articulo", products);
        tables.put("stock", List.of(MasterDataTestFixtures.stock("01","0","-2031.0000"),
                MasterDataTestFixtures.stock("01","000001","3.0000"),
                MasterDataTestFixtures.stock("01","000579","3.0000")));
        tables.put("ticket", List.of(HistoricalDocumentTestFixtures.ticket("001","2026-08-20","0","24.6800","24.6800","1","","0")));
        var line = new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("001","0","Nombre histórico original","2.0000","12.3400"));
        line.put("IVA","21.00"); line.put("BaseImponible","20.4000"); line.put("ImporteIVA","4.2800"); line.put("SubTotal","24.6800");
        tables.put("ticketarticulo", List.of(line));
        Path path = temporary.resolve("synthetic-batch-adoption.BHB");
        MasterDataTestFixtures.createArchive(path, tables);
        return path;
    }

    private Path source(boolean barcodeCollision,int ordinal,String name) throws Exception {
        var tables=new LinkedHashMap<String,List<Map<String,String>>>();
        tables.put("ivatipo",List.of(MasterDataTestFixtures.vatType("01")));
        tables.put("almacen",List.of(MasterDataTestFixtures.warehouse("01")));
        tables.put("articuloclase",List.of(MasterDataTestFixtures.category("10","01")));
        var product=new LinkedHashMap<>(MasterDataTestFixtures.product("0","","0","10"));
        product.put("NombreES",name); product.put("Oferta","0");
        for(String field:List.copyOf(product.keySet())) if(field.startsWith("Precio")) product.put(field,"0.0000");
        if(barcodeCollision) {
            var other=new LinkedHashMap<>(product); other.put("ArticuloID","1"); other.put("CodigoBarra","0");
            tables.put("articulo",List.of(product,other));
        } else if(ordinal==2) {
            var other=new LinkedHashMap<>(product); other.put("ArticuloID","2"); other.put("NombreES","Otro producto");
            tables.put("articulo",List.of(other,product));
        } else tables.put("articulo",List.of(product));
        tables.put("stock",List.of(MasterDataTestFixtures.stock("01","0","-2031.0000")));
        tables.put("ticket",List.of(HistoricalDocumentTestFixtures.ticket("001","2026-08-20","0","24.6800","24.6800","1","","0")));
        var line=new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("001","0","Nombre histórico original","2.0000","12.3400"));
        line.put("IVA","21.00"); line.put("BaseImponible","20.4000"); line.put("ImporteIVA","4.2800"); line.put("SubTotal","24.6800");
        tables.put("ticketarticulo",List.of(line));
        Path path=temporary.resolve("synthetic-"+UUID.randomUUID()+".BHB"); MasterDataTestFixtures.createArchive(path,tables); return path;
    }
}
