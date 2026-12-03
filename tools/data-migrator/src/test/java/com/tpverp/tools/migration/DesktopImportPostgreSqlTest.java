package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;
import static com.tpverp.tools.migration.MigrationImportSql.update;

import java.math.BigDecimal;
import java.nio.file.Path;
import java.sql.Connection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DesktopImportPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void importsTransformedMastersLoyaltyAndImmutableHistoryWithRollbackAndRetry() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(); UUID store = UUID.randomUUID(); UUID migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            session.open(source());
            JsonNode plan = json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[
                        {"id":"swap","table":"articulo","type":"PRODUCT_IDENTIFIER","mode":"SWAP"},
                        {"id":"product-name","table":"articulo","type":"COLUMN_MAPPING","sourceField":"NombreCN","targetField":"targetName"},
                        {"id":"product-description","table":"articulo","type":"COLUMN_MAPPING","sourceField":"NombreES","targetField":"targetDescription"},
                        {"id":"product-comments","table":"articulo","type":"COLUMN_MAPPING","sourceField":"MultiCodigo","targetField":"targetComments"},
                        {"id":"customer-email","table":"cliente","type":"COLUMN_MAPPING","sourceField":"Telefono2","targetField":"targetEmail"},
                        {"id":"customer-document-type","table":"cliente","type":"FIELD_MAPPING","constantValue":"OTRO","targetField":"targetDocumentType"},
                        {"id":"supplier-name","table":"proveedor","type":"COLUMN_MAPPING","sourceField":"PersonaContacto","targetField":"targetName"},
                        {"id":"supplier-contact","table":"proveedor","type":"COLUMN_MAPPING","sourceField":"NombreES","targetField":"targetContactName"},
                        {"id":"supplier-trade","table":"proveedor","type":"COLUMN_MAPPING","sourceField":"Email","targetField":"targetTradeName"},
                        {"id":"taxes","table":"articulo","type":"FIELD_MAPPING","sourceField":"ArticuloID",
                         "targetField":"targetTaxesIncluded","mapping":{"000001":"true"}},
                        {"id":"offer-mode","table":"articulo","type":"FIELD_MAPPING","targetField":"targetPriceUseMode","constantValue":"OFFER_PRICE"},
                        {"id":"offer-start","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferStartsOn","constantValue":"2026-08-20"},
                        {"id":"offer-end","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferEndsOn","constantValue":"2026-12-31"},
                        {"id":"points","table":"punto","type":"POINTS_TO_LOYALTY","pointsField":"Saldo",
                         "customerField":"ClienteID","pointsPerUnit":"20","eurosPerUnit":"1","destination":"LOYALTY"}
                    ]}
                    """.formatted(session.sourceSha256()));
            JsonNode resolution = json.readTree("""
                    {"parties":[
                      {"kind":"CUSTOMER","sourceId":"0001","resolvedDocumentType":"OTRO","resolvedDocumentNumber":"CLIENTE-1"},
                      {"kind":"CUSTOMER","sourceId":"0002","resolvedDocumentType":"OTRO","resolvedDocumentNumber":"CLIENTE-2"},
                      {"kind":"SUPPLIER","sourceId":"0007","resolvedDocumentType":"OTRO","resolvedDocumentNumber":"PROVEEDOR-1"}
                    ],"productIdentifiers":[],"vouchers":[]}
                    """);
            connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            assertThrows(IllegalArgumentException.class, () -> new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, null));
            connection.rollback();
            assertEquals(0, scalar(connection, "select count(*) from cliente"));
            assertEquals(0, scalar(connection, "select count(*) from tienda where migracion_datos is not null"));
            JsonNode zeroOfferPlan = plan.deepCopy();
            ((tools.jackson.databind.node.ArrayNode) zeroOfferPlan.path("rules")).add(json.readTree("""
                    {"id":"zero-offer","table":"articulo","type":"FIELD_MAPPING",
                     "targetField":"targetOfferPrice","constantValue":"0"}
                    """));
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(zeroOfferPlan));
            assertThrows(IllegalArgumentException.class,
                    () -> new DesktopMasterImportWriter(connection, migration, company, store).write(session, zeroOfferPlan, resolution));
            assertEquals(0, scalar(connection, "select count(*) from producto"));
            connection.rollback();
            JsonNode fiscalConflictPlan = plan.deepCopy();
            ((tools.jackson.databind.node.ArrayNode) fiscalConflictPlan.path("rules")).add(json.readTree("""
                    {"id":"document-conflict","table":"cliente","type":"COLUMN_MAPPING",
                     "sourceField":"EmpresaID","targetField":"targetDocumentNumber"}
                    """));
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(fiscalConflictPlan));
            assertEquals("MAPPING_RESOLUTION_CONFLICT", assertThrows(IllegalArgumentException.class,
                    () -> new DesktopMasterImportWriter(connection, migration, company, store).write(session, fiscalConflictPlan, resolution)).getMessage());
            assertEquals(0, scalar(connection, "select count(*) from cliente"));
            connection.rollback();
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            var expectedSource = MigrationSourceExpectations.freeze(session,plan);
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, resolution);
            new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
            new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
            assertEquals(20, scalar(connection, "select count(*) from migracion_reconciliacion where conforme"));
            assertEquals(1, scalar(connection, "select count(*) from familia where predeterminada and family_id='GENERAL' and family_code='000' and nombre='GENERAL'"));
            assertEquals(2, scalar(connection, "select count(distinct family_id) from familia where not predeterminada and family_id<>'GENERAL'"));
            assertEquals(3, scalar(connection, "select count(distinct family_code) from familia"));
            assertEquals(2, scalar(connection, "select count(distinct subfamily_id) from subfamilia where subfamily_id<>'SUBFAMILIA'"));
            assertEquals(2, scalar(connection, "select count(distinct subfamily_code) from subfamilia"));
            assertEquals(4, scalar(connection, "select count(*) from migracion_correspondencia where entidad_destino in ('FAMILIA','SUBFAMILIA')"));
            assertEquals(1, scalar(connection, """
                    select count(*) from producto p join producto_precio price on price.producto_id=p.id and price.tarifa='OFERTA'
                    where p.oferta_activa and p.price_use_mode='OFFER_PRICE' and p.discount_type='DISCOUNT_PRICE'
                      and p.oferta_desde=date '2026-08-20' and p.oferta_hasta=date '2026-12-31' and price.importe=9.990
                    """));
            assertEquals(1, scalar(connection, "select count(*) from producto_identificador where tipo='CODIGO' and valor='00999'"));
            assertEquals(1, scalar(connection, "select count(*) from producto_identificador where tipo='CODIGO_BARRAS' and valor='000001'"));
            assertEquals(1, scalar(connection, "select count(*) from producto where nombre='Mapped product' and descripcion='Product' and comments is null"));
            assertEquals(2, scalar(connection, "select count(*) from cliente where email='mapped@example.test'"));
            assertEquals(1, scalar(connection, "select count(*) from proveedor where razon_social='Contacto' and nombre_comercial is null"));
            assertEquals(1, scalar(connection, "select count(*) from comercial where nombre='Party'"));
            assertEquals(1, scalar(connection, "select count(*) from existencia where cantidad=-2.5"));
            assertEquals(1, scalar(connection, "select count(*) from member_balance_lot where balance_type='LOYALTY' and amount_remaining=1.05 and expires_at is null"));
            assertEquals(1, scalar(connection, "select count(*) from migracion_apertura_operativa where entidad_destino='SALDO_FIDELIZACION' and valor_destino=0 and puntos_convertidos=0"));
            assertEquals(1, scalar(connection, "select count(*) from miembro where member_points=0 and member_balance=1.05 and official_member_balance=0"));
            assertEquals(1, scalar(connection, "select count(*) from vale where saldo=8.25 and caduca_el is null and status='ACTIVE'"));
            assertEquals(1, scalar(connection, "select count(*) from vale where saldo=0 and importe_inicial=7.00 and status='CONSUMED'"));
            assertEquals(2, scalar(connection, """
                    select count(*) from vale where codigo in ('1','2') and tickets_origen='["001"]'::jsonb
                    and impresion_snapshot->'traceability'->0->>'operation'='ORIGEN'
                    and impresion_snapshot->'traceability'->0->>'documentNumber'='001'
                    """));
            assertEquals(0, scalar(connection, "select count(*) from vale_evento"));
            assertEquals(1, scalar(connection, "select count(*) from documento_linea where codigo='000001' and producto_id is not null and cantidad=1 and origen_externo is not null"));
            var ledger = new MigrationRunLedger();
            ledger.verifySource(connection,migration,company,store,expectedSource);
            ledger.finish(connection,migration,company,store);
            connection.commit();
            assertEquals(1, scalar(connection, "select count(*) from tienda where migracion_datos->>'estado'='COMPLETADA'"));
            assertEquals(0, scalar(connection, "select count(*) from pg_class where relname in ('migracion_origen','migracion_correspondencia','migracion_apertura_operativa','migracion_reconciliacion') and relnamespace=pg_my_temp_schema()"));
            assertThrows(IllegalStateException.class, () -> update(connection, "update documento set total=0 where estado='HISTORICO'"));
            connection.rollback();
            assertEquals(1, scalar(connection, "select count(*) from documento where estado='HISTORICO' and total=12.34"));
        }
    }

    @Test void writesEveryProductAndItsPricesButNoCopyOfASharedSecondaryBarcode() throws Exception {
        Path source = createSource(temporary.resolve("shared-secondary.BHB"), 4, false, false, products -> {
            // Even exactly equal names and prices on every row are irrelevant to identity.
            products.forEach(product -> product.put("NombreES", "Mismo artículo descrito"));
            products.get(0).put("CodigoBarra", "TEXTO-COMPARTIDO");
            products.get(1).put("CodigoBarra", "TEXTO-COMPARTIDO");
        });
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            session.open(source);
            var plan = new DesktopGatewayFreshInstallationPostgreSqlTest().plan(session.sourceSha256());
            for (var rule : plan.path("rules")) {
                if ("PRODUCT_IDENTIFIER".equals(rule.path("type").asText()))
                    ((tools.jackson.databind.node.ObjectNode) rule).put("mode", "KEEP");
            }
            var resolution = json.valueToTree(session.resolutions());
            for (var party : resolution.path("parties")) {
                ((tools.jackson.databind.node.ObjectNode) party).put("resolvedDocumentType", "OTRO")
                        .put("resolvedDocumentNumber", party.path("kind").asText() + "-" + party.path("sourceId").asText());
            }
            var sim = json.valueToTree(session.simulate(plan, resolution));
            assertTrue(sim.path("accepted").asBoolean(), () -> sim.path("issues").toString());
            connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            var expectations = MigrationSourceExpectations.freeze(session, plan);
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, resolution);
            new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
            new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
            new MigrationRunLedger().verifySource(connection, migration, company, store, expectations);
            assertEquals(4, scalar(connection, """
                    select count(distinct p.id) from producto p join producto_precio pp on pp.producto_id=p.id
                    where p.nombre='Mismo artículo descrito' and p.precio_compra=5.67 and pp.tarifa='VENTA' and pp.importe=12.34
                    """));
            assertEquals(4, scalar(connection, """
                    select count(distinct producto_id) from producto_identificador
                    where tipo='CODIGO' and valor in ('000001','P00000002','P00000003','P00000004')
                    """));
            assertEquals(0, scalar(connection, "select count(*) from producto_identificador where valor='TEXTO-COMPARTIDO'"));
            assertEquals(2, scalar(connection, """
                    select count(distinct producto_id) from producto_identificador
                    where tipo='CODIGO_BARRAS' and valor in ('B000000000003','B000000000004')
                    """));
            assertEquals(6, scalar(connection, "select count(*) from producto_identificador"));
            assertEquals(1, scalar(connection, """
                    select count(*) from documento_linea l join producto_identificador i on i.producto_id=l.producto_id
                    where i.tipo='CODIGO' and i.valor='000001' and l.codigo='000001'
                    """));
            connection.rollback();
        }
    }

    @Test void adoptsOnlyTheSingleActiveSourceGeneralAndKeepsStockOnTheNativeDefault() throws Exception {
        var general = new LinkedHashMap<>(MasterDataTestFixtures.warehouse("01")); general.put("NombreES", "GENERAL");
        var secondary = new LinkedHashMap<>(MasterDataTestFixtures.warehouse("02")); secondary.put("NombreES", "Reserva");
        Path source = createWarehouseSource(temporary.resolve("warehouse-general.BHB"), List.of(general, secondary),
                List.of(MasterDataTestFixtures.stock("01", "000001", "-2.5000"),
                        MasterDataTestFixtures.stock("02", "000001", "3.0000")));
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            session.open(source);
            JsonNode plan = new DesktopGatewayFreshInstallationPostgreSqlTest().plan(session.sourceSha256());
            JsonNode resolution = syntheticPartyResolution(session);
            assertTrue(json.valueToTree(session.simulate(plan, resolution)).path("accepted").asBoolean());
            connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, resolution);
            assertEquals(1, scalar(connection, "select count(*) from almacen where id='" + store + "' and predeterminado and activo and nombre='GENERAL'"));
            assertEquals(2, scalar(connection, "select count(*) from almacen where tienda_id='" + store + "'"));
            assertEquals(2, scalar(connection, "select count(*) from migracion_correspondencia where entidad_destino='ALMACEN'"));
            assertEquals(1, scalar(connection, "select count(*) from migracion_correspondencia where entidad_destino='ALMACEN' and identificador_origen='01' and identificador_destino='" + store + "'"));
            assertEquals(1, scalar(connection, "select count(*) from existencia where almacen_id='" + store + "' and cantidad=-2.500"));
            assertEquals(1, scalar(connection, "select count(*) from existencia e join almacen a on a.id=e.almacen_id where a.nombre='Reserva' and e.cantidad=3.000"));
            assertEquals(1, scalar(connection, "select count(*) from producto_identificador where tipo='CODIGO' and valor='00999'"));
            assertEquals(1, scalar(connection, "select count(*) from producto where nombre='Product'"));
            connection.rollback();
        }
    }

    @Test void keepsHomonymousSourceWarehousesSeparateFromEachOtherAndNativeGeneral() throws Exception {
        var first = new LinkedHashMap<>(MasterDataTestFixtures.warehouse("01")); first.put("NombreES", "GENERAL");
        var second = new LinkedHashMap<>(MasterDataTestFixtures.warehouse("02")); second.put("NombreES", " general ");
        Path source = createWarehouseSource(temporary.resolve("warehouse-homonyms.BHB"), List.of(first, second),
                List.of(MasterDataTestFixtures.stock("01", "000001", "-2.5000"),
                        MasterDataTestFixtures.stock("02", "000001", "3.0000")));
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            session.open(source);
            JsonNode plan = new DesktopGatewayFreshInstallationPostgreSqlTest().plan(session.sourceSha256());
            JsonNode resolution = syntheticPartyResolution(session);
            assertTrue(json.valueToTree(session.simulate(plan, resolution)).path("accepted").asBoolean());
            connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, resolution);
            assertEquals(3, scalar(connection, "select count(*) from almacen where tienda_id='" + store + "'"));
            assertEquals(1, scalar(connection, "select count(*) from almacen where id='" + store + "' and predeterminado and nombre='GENERAL'"));
            assertEquals(2, scalar(connection, "select count(*) from almacen where tienda_id='" + store + "' and not predeterminado and nombre ilike '%[origen %'"));
            assertEquals(2, scalar(connection, "select count(*) from almacen where tienda_id='" + store + "' and not predeterminado and notas like 'Migración de datos · almacén origen % · nombre original: %'"));
            assertEquals(2, scalar(connection, "select count(distinct identificador_destino) from migracion_correspondencia where entidad_destino='ALMACEN'"));
            assertEquals(0, scalar(connection, "select count(*) from existencia where almacen_id='" + store + "'"));
            assertEquals(1, scalar(connection, "select count(*) from existencia e join migracion_correspondencia m on m.identificador_destino=e.almacen_id where m.entidad_destino='ALMACEN' and m.identificador_origen='01' and e.cantidad=-2.500"));
            assertEquals(1, scalar(connection, "select count(*) from existencia e join migracion_correspondencia m on m.identificador_destino=e.almacen_id where m.entidad_destino='ALMACEN' and m.identificador_origen='02' and e.cantidad=3.000"));
            connection.rollback();
        }
    }

    @Test void doesNotAdoptAnInactiveSourceGeneral() throws Exception {
        var blocked = new LinkedHashMap<>(MasterDataTestFixtures.warehouse("01"));
        blocked.put("NombreES", "GENERAL"); blocked.put("Bloqueado", "1");
        Path source = createWarehouseSource(temporary.resolve("warehouse-blocked.BHB"), List.of(blocked),
                List.of(MasterDataTestFixtures.stock("01", "000001", "-2.5000")));
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            session.open(source);
            JsonNode plan = new DesktopGatewayFreshInstallationPostgreSqlTest().plan(session.sourceSha256());
            JsonNode resolution = syntheticPartyResolution(session);
            connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, resolution);
            assertEquals(1, scalar(connection, "select count(*) from almacen where id='" + store + "' and predeterminado and activo and nombre='GENERAL'"));
            assertEquals(1, scalar(connection, "select count(*) from almacen where tienda_id='" + store + "' and not predeterminado and not activo and nombre like 'GENERAL [origen %'"));
            assertEquals(0, scalar(connection, "select count(*) from existencia where almacen_id='" + store + "'"));
            assertEquals(1, scalar(connection, "select count(*) from existencia e join almacen a on a.id=e.almacen_id where not a.predeterminado and e.cantidad=-2.500"));
            connection.rollback();
        }
    }

    private JsonNode syntheticPartyResolution(DesktopMigrationSession session) {
        var resolution = (tools.jackson.databind.node.ObjectNode) json.valueToTree(session.resolutions());
        for (var party : resolution.path("parties")) {
            ((tools.jackson.databind.node.ObjectNode) party).put("resolvedDocumentType", "OTRO")
                    .put("resolvedDocumentNumber", party.path("kind").asText() + "-" + party.path("sourceId").asText());
        }
        return resolution;
    }

    static void initializeStore(Connection connection, UUID company, UUID store) {
        update(connection, """
                insert into empresa(id,tax_id,razon_social,domicilio_fiscal)
                values (?,'TEST-ID','Test','{"linea1":"x","ciudad":"x","codigoPostal":"1","provincia":"x","pais":"ES"}')
                """, company);
        update(connection, """
                insert into tienda(id,empresa_id,nombre,direccion,address_normalized_hash,timezone,moneda,locale,codigo_tienda)
                values (?,?,'Test','{"linea1":"x","ciudad":"x","codigoPostal":"1","provincia":"x","pais":"ES"}',
                    'test','Atlantic/Canary','EUR','es-ES','001')
                """, store, company);
        // CommercialBootstrapService's mandatory catalog baseline is preserved.
        update(connection, "insert into almacen(id,tienda_id,nombre,predeterminado,activo) values (?,?,'GENERAL',true,true)", store, store);
        update(connection, """
                insert into familia(id,tienda_id,family_id,family_code,nombre,predeterminada)
                values (?,?,'GENERAL','000','GENERAL',true)
                """, store, store);
        update(connection, "insert into impuesto_tienda(id,tienda_id,porcentaje,activo,predeterminado) values (?,?,21,true,true)", UUID.randomUUID(), store);
    }

    static void start(Connection connection, UUID migration, UUID company, UUID store, String source, String plan) throws java.sql.SQLException {
        new MigrationRunLedger().start(connection,migration,company,store,source,plan,"A".repeat(64),null);
    }

    private Path source() throws Exception {
        return createSource(temporary.resolve("migration-source.BHB"));
    }

    static Path createSource(Path source) throws Exception {
        return createSource(source, 1);
    }

    static Path createSource(Path source, int productCount) throws Exception {
        return createSource(source, productCount, false);
    }

    static Path createSource(Path source, int productCount, boolean includeOpeningDebts) throws Exception {
        return createSource(source, productCount, includeOpeningDebts, false);
    }

    static Path createSource(Path source, int productCount, boolean includeOpeningDebts, boolean includeHistoricalTax) throws Exception {
        return createSource(source, productCount, includeOpeningDebts, includeHistoricalTax, products -> {});
    }

    private static Path createSource(Path source, int productCount, boolean includeOpeningDebts, boolean includeHistoricalTax,
            java.util.function.Consumer<List<Map<String, String>>> customizeProducts) throws Exception {
        return createSource(source, productCount, includeOpeningDebts, includeHistoricalTax, customizeProducts, tables -> {});
    }

    private static Path createWarehouseSource(Path source, List<Map<String, String>> warehouses,
            List<Map<String, String>> stock) throws Exception {
        return createSource(source, 1, false, false, products -> {}, tables -> {
            tables.put("almacen", warehouses);
            tables.put("stock", stock);
        });
    }

    private static Path createSource(Path source, int productCount, boolean includeOpeningDebts, boolean includeHistoricalTax,
            java.util.function.Consumer<List<Map<String, String>>> customizeProducts,
            java.util.function.Consumer<Map<String, List<Map<String, String>>>> customizeTables) throws Exception {
        if (productCount < 1 || productCount > 10_000) throw new IllegalArgumentException("TEST_PRODUCT_COUNT_INVALID");
        Map<String, List<Map<String, String>>> tables = new LinkedHashMap<>();
        tables.put("ivatipo", List.of(MasterDataTestFixtures.vatType("01")));
        tables.put("almacen", List.of(MasterDataTestFixtures.warehouse("01")));
        var secondFamily = new LinkedHashMap<>(MasterDataTestFixtures.category("20", "01"));
        secondFamily.put("NombreES", "Second category");
        var firstChild = new LinkedHashMap<>(MasterDataTestFixtures.category("11", "01"));
        firstChild.put("PadreID", "10"); firstChild.put("NombreES", "First child");
        var secondChild = new LinkedHashMap<>(MasterDataTestFixtures.category("12", "01"));
        secondChild.put("PadreID", "10"); secondChild.put("NombreES", "Second child");
        tables.put("articuloclase", List.of(MasterDataTestFixtures.category("10", "01"), secondFamily, firstChild, secondChild));
        var customer1 = new LinkedHashMap<>(MasterDataTestFixtures.customer("0001")); customer1.put("Telefono2", "mapped@example.test");
        var customer2 = new LinkedHashMap<>(MasterDataTestFixtures.customer("0002")); customer2.put("Telefono2", "mapped@example.test");
        tables.put("cliente", List.of(customer1, customer2));
        var supplier = new LinkedHashMap<>(MasterDataTestFixtures.supplier("0007")); supplier.put("PersonaContacto", "Contacto");
        supplier.put("NombreCN", "Original trade name");
        tables.put("proveedor", List.of(supplier));
        var product = new LinkedHashMap<>(MasterDataTestFixtures.product("000001", "00999", "0007", "10"));
        product.put("NombreCN", "Mapped product"); product.put("Observacion", "Original comments");
        var products = new java.util.ArrayList<Map<String,String>>(); products.add(product);
        var stock = new java.util.ArrayList<Map<String,String>>();
        stock.add(MasterDataTestFixtures.stock("01", "000001", "-2.5000"));
        stock.add(MasterDataTestFixtures.stock("01", "MISSING", "0.0000"));
        for (int index = 2; index <= productCount; index++) {
            String code = "P%08d".formatted(index);
            var additional = new LinkedHashMap<>(product);
            additional.put("ArticuloID", code); additional.put("CodigoBarra", "B%012d".formatted(index));
            additional.put("NombreES", "Synthetic product " + index);
            products.add(additional);
            stock.add(MasterDataTestFixtures.stock("01", code, "3.0000"));
        }
        customizeProducts.accept(products);
        tables.put("articulo", products); tables.put("stock", stock);
        tables.put("vale", List.of(voucher("1", "VALE-A", "8.2500", "0"), voucher("2", "VALE-B", "7.0000", "1")));
        tables.put("punto", List.of(Map.of("ClienteID", "0001", "Saldo", "21.0000"), Map.of("ClienteID", "0002", "Saldo", "0.0000")));
        tables.put("ticket", List.of(HistoricalDocumentTestFixtures.ticket("001", "2026-08-20", "0001", "12.3400", "12.3400", "1", "", "0")));
        var line = new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("001", "000001", "Producto", "1.0000", "12.3400"));
        if (includeHistoricalTax) {
            line.put("IVA", "21.00"); line.put("BaseImponible", "10.2000"); line.put("ImporteIVA", "2.1400");
        }
        line.put("SubTotal", "12.3400"); tables.put("ticketarticulo", List.of(line));
        if (includeOpeningDebts) {
            var customerDebt = LegacyOpeningDebtPlanTest.source("ticketsincobrado", "901", "50.00", "20.00").values();
            customerDebt.put("EmpresaID", "0001");
            var supplierDebt = LegacyOpeningDebtPlanTest.source("otrosinpagado", "902", "70.00", "20.00").values();
            supplierDebt.put("EmpresaID", "0007");
            tables.put("ticketsincobrado", List.of(customerDebt));
            tables.put("otrosinpagado", List.of(supplierDebt));
        }
        customizeTables.accept(tables);
        MasterDataTestFixtures.createArchive(source, tables); return source;
    }

    private static Map<String, String> voucher(String id, String code, String amount, String used) {
        return Map.of("DocumentoNo", id, "Localizador", code, "Importe", amount, "Usado", used, "Caducado", "0",
                "Fecha", "2026-08-20", "FechaCaducada", "", "DocumentoOrigenTipo", "Ticket", "DocumentoOrigenNo", "001");
    }

    static long scalar(Connection connection, String sql) throws Exception {
        try (var query = connection.createStatement(); var row = query.executeQuery(sql)) { assertTrue(row.next()); return row.getLong(1); }
    }
}
