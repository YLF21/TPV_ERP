package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** Real SQL writer, synthetic archive and an isolated disposable PostgreSQL schema. */
class DesktopPartyOmissionPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void typoCustomerIsAbsentFromDestinationAndReconciledWithSameDurableAudit() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            var fixture = new DesktopTypoCustomerOmissionsTest(); fixture.directory = temporary;
            var excluded = fixture.customer("C1", "ERRATA");
            var retained = fixture.customer("C2", "CUSTOMER-2");
            session.open(fixture.archive(Map.of("cliente", List.of(excluded, retained))));
            var plan = fixture.plan(session, "[1]");
            plan.set("rules", json.readTree("""
                    [{"id":"type","table":"cliente","type":"FIELD_MAPPING","constantValue":"OTRO","targetField":"targetDocumentType"}]
                    """));
            var omissions = DesktopPartyOmissions.inspect(session, plan);
            var expected = MigrationSourceExpectations.freeze(session, plan);
            assertEquals(1L, expected.authorizedPartyOmissions().get("CLIENTES"));
            connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, json.valueToTree(session.resolutions(plan)));
            new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
            new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
            assertEquals(1, scalar(connection, "select count(*) from cliente"));
            assertEquals(0, scalar(connection, "select count(*) from migracion_correspondencia where entidad_destino='CLIENTES' and identificador_origen='C1'"));
            assertEquals(1, scalar(connection, """
                    select count(*) from migracion_reconciliacion where registros_omitidos=1
                    and resultado_codigo='OMISION_TERCERO_SOLO_ORIGEN_APROBADA' and conforme
                    """));
            var ledger = new MigrationRunLedger();
            ledger.verifySource(connection, migration, company, store, expected);
            var receipt = ledger.finish(connection, migration, company, store, List.of(), omissions.audit());
            assertEquals(omissions.audit(), receipt.get("sourceOnlyParties"));
            connection.commit();
            assertEquals(1, scalar(connection, "select count(*) from tienda where migracion_datos->'sourceOnlyParties'->>'customers'='1'"));
        }
    }

    @Test void retainsProductsStockPricesAndHistoryButNotAuthorizedPartiesContactsOrSupplierLinks() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(), store=UUID.randomUUID(), migration=UUID.randomUUID();
            initializeStore(connection,company,store);
            session.open(source());
            var plan = json.readTree("""
                    {"version":1,"sourceSha256":"%s","sourceOnlyParties":{"cliente":[1],"proveedor":[1]},"rules":[
                      {"id":"customer-type","table":"cliente","type":"FIELD_MAPPING","sourceField":"EmpresaID","targetField":"targetDocumentType","mapping":{"C2":"OTRO"}},
                      {"id":"supplier-type","table":"proveedor","type":"FIELD_MAPPING","sourceField":"EmpresaID","targetField":"targetDocumentType","mapping":{"S2":"OTRO"}},
                      {"id":"identifiers","table":"articulo","type":"PRODUCT_IDENTIFIER","mode":"KEEP"},
                      {"id":"taxes","table":"articulo","type":"FIELD_MAPPING","targetField":"targetTaxesIncluded","constantValue":"true"},
                      {"id":"offer","table":"articulo","type":"FIELD_MAPPING","targetField":"targetPriceUseMode","constantValue":"OFFER_PRICE"},
                      {"id":"offer-start","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferStartsOn","constantValue":"2026-08-20"},
                      {"id":"offer-end","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferEndsOn","constantValue":"2026-12-31"}
                    ]}
                    """.formatted(session.sourceSha256()));
            var resolution = json.readTree("""
                    {"parties":[
                      {"kind":"CUSTOMER","sourceId":"C2","resolvedDocumentType":"OTRO","resolvedDocumentNumber":"CUSTOMER-2"},
                      {"kind":"SUPPLIER","sourceId":"S2","resolvedDocumentType":"OTRO","resolvedDocumentNumber":"SUPPLIER-2"}
                    ],"productIdentifiers":[],"vouchers":[]}
                    """);
            var omissions = DesktopPartyOmissions.inspect(session,plan);
            var expected = MigrationSourceExpectations.freeze(session,plan);
            assertEquals(Map.of("CLIENTES",1L,"PROVEEDORES",1L,"CONTACTOS_PROVEEDOR",1L,"PRODUCTOS_PROVEEDORES",1L),
                    expected.authorizedPartyOmissions());
            connection.setAutoCommit(false);
            start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan));
            new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,resolution);
            new DesktopDebtImportWriter(connection,migration,company,store).write(session,plan);
            new DesktopHistoryImportWriter(connection,migration,company,store).write(session,plan);
            assertEquals(1,scalar(connection,"select count(*) from cliente"));
            assertEquals(1,scalar(connection,"select count(*) from proveedor"));
            assertEquals(1,scalar(connection,"select count(*) from comercial"));
            assertEquals(2,scalar(connection,"select count(*) from producto"));
            assertEquals(8,scalar(connection,"select count(*) from producto_precio"));
            assertEquals(2,scalar(connection,"select count(*) from existencia where cantidad=3.5"));
            assertEquals(1,scalar(connection,"select count(*) from producto_proveedor"));
            assertEquals(1,scalar(connection,"""
                    select count(*) from producto p where p.nombre='Product without supplier'
                      and not exists(select 1 from producto_proveedor pp where pp.producto_id=p.id)
                    """));
            assertEquals(1,scalar(connection,"""
                    select count(*) from documento where estado='HISTORICO' and cliente_id is null
                      and origen_externo->>'tercero_nombre'='Excluded customer' and total=12.34
                    """));
            assertEquals(1,scalar(connection,"""
                    select count(*) from documento where estado='HISTORICO' and proveedor_id is null
                      and origen_externo->>'tercero_nombre'='Excluded supplier' and total=7.00
                    """));
            assertEquals(2,scalar(connection,"select count(*) from documento_linea where producto_id is not null"));
            assertEquals(4,scalar(connection,"""
                    select count(*) from migracion_reconciliacion where registros_omitidos=1
                      and resultado_codigo='OMISION_TERCERO_SOLO_ORIGEN_APROBADA' and conforme
                    """));
            var ledger = new MigrationRunLedger();
            ledger.verifySource(connection,migration,company,store,expected);
            assertThrows(IllegalStateException.class,()->ledger.finish(connection,migration,company,store));
            assertEquals(0,scalar(connection,"select count(*) from tienda where migracion_datos is not null"));
            var receipt = ledger.finish(connection,migration,company,store,List.of(),omissions.audit());
            assertEquals(omissions.audit(),receipt.get("sourceOnlyParties"));
            connection.commit();
            assertEquals(1,scalar(connection,"""
                    select count(*) from tienda where migracion_datos->'sourceOnlyParties'->>'customers'='1'
                      and migracion_datos->'sourceOnlyParties'->>'supplierContacts'='1'
                      and migracion_datos->'sourceOnlyParties'->>'productSupplierLinks'='1'
                    """));
        }
    }

    private Path source() throws Exception {
        Map<String,List<Map<String,String>>> tables = new LinkedHashMap<>();
        tables.put("ivatipo",List.of(MasterDataTestFixtures.vatType("01")));
        tables.put("almacen",List.of(MasterDataTestFixtures.warehouse("01")));
        tables.put("articuloclase",List.of(MasterDataTestFixtures.category("10","01")));
        var excludedCustomer=new LinkedHashMap<>(MasterDataTestFixtures.customer("C1"));
        excludedCustomer.put("NombreES","Excluded customer"); excludedCustomer.put("SerSocio","0");
        tables.put("cliente",List.of(excludedCustomer,MasterDataTestFixtures.customer("C2")));
        var excludedSupplier=new LinkedHashMap<>(MasterDataTestFixtures.supplier("S1"));
        excludedSupplier.put("NombreES","Excluded supplier"); excludedSupplier.put("PersonaContacto","Excluded contact");
        var retainedSupplier=new LinkedHashMap<>(MasterDataTestFixtures.supplier("S2"));
        retainedSupplier.put("PersonaContacto","Retained contact");
        tables.put("proveedor",List.of(excludedSupplier,retainedSupplier));
        var first=new LinkedHashMap<>(MasterDataTestFixtures.product("P1","B1","S1","10"));
        first.put("NombreES","Product without supplier");
        tables.put("articulo",List.of(first,MasterDataTestFixtures.product("P2","B2","S2","10")));
        tables.put("stock",List.of(MasterDataTestFixtures.stock("01","P1","3.5000"),
                MasterDataTestFixtures.stock("01","P2","3.5000")));
        tables.put("ticket",List.of(HistoricalDocumentTestFixtures.ticket("T1","2026-08-20","C1","12.3400","12.3400","1","","0")));
        tables.put("albaranproveedor",List.of(HistoricalDocumentTestFixtures.document("A1","2026-08-20","S1","7.0000","1")));
        var saleLine=new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("T1","P1","Product","1.0000","12.3400"));
        saleLine.put("SubTotal","12.3400"); tables.put("ticketarticulo",List.of(saleLine));
        var purchaseLine=new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("A1","P1","Product","1.0000","7.0000"));
        purchaseLine.put("SubTotal","7.0000"); tables.put("albaranproveedorarticulo",List.of(purchaseLine));
        Path archive=temporary.resolve("synthetic-party-omissions.BHB");
        MasterDataTestFixtures.createArchive(archive,tables); return archive;
    }
}
