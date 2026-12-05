package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Synthetic sources only; real SQL runs exclusively in the disposable test database schema. */
class DesktopPartyReviewImportPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void unifiesMastersKeepsEveryMappingAddressContactDebtAndHistoricalLineAndRollsBack() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();
            initializeStore(connection,company,store);
            session.open(source(false, false, 1));
            JsonNode plan=plan(session);
            connection.setAutoCommit(false);
            start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan));
            for (int attempt=0;attempt<2;attempt++) {
                new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,null);
                new DesktopDebtImportWriter(connection,migration,company,store).write(session,plan);
                new DesktopHistoryImportWriter(connection,migration,company,store).write(session,plan);
                assertEquals(1,scalar(connection,"select count(*) from cliente where nombre_fiscal='Unified customer' and numero_documento='CUSTOMEREDITED'"));
                assertEquals(1, scalar(connection, "select count(*) from customer_identity_queue"));
                assertEquals(1,scalar(connection,"select count(*) from proveedor where razon_social='Unified supplier' and numero_documento='SUPPLIEREDITED'"));
                assertEquals(4,scalar(connection,"select count(*) from migracion_correspondencia where entidad_destino in ('CLIENTE','PROVEEDOR')"));
                assertEquals(2,scalar(connection,"select count(distinct identificador_destino) from migracion_correspondencia where entidad_destino in ('CLIENTE','PROVEEDOR')"));
                assertEquals(1,scalar(connection,"select count(*) from cliente where direccion='Customer 2' and addresses_json->0->'address'->>'address'='Customer 2' and jsonb_array_length(addresses_json)=3"));
                assertEquals(1,scalar(connection,"select count(*) from proveedor where direccion='Supplier 2' and addresses_json->0->'address'->>'address'='Supplier 2' and jsonb_array_length(addresses_json)=3"));
                assertEquals(1,scalar(connection,"select count(*) from comercial"));
                assertEquals(2,scalar(connection,"select count(*) from migracion_correspondencia where entidad_destino='CONTACTO_PROVEEDOR'"));
                assertEquals(1,scalar(connection,"select count(*) from proveedor_comercial where principal"));
                assertEquals(1,scalar(connection,"select count(*) from miembro where member_balance=1.00 and num_member='CARD-1'"));
                assertEquals(1,scalar(connection,"select count(*) from producto_proveedor pp join proveedor p on p.id=pp.proveedor_id where p.numero_documento='SUPPLIEREDITED'"));
                assertEquals(2,scalar(connection,"select count(*) from documento where tipo='APERTURA_DEUDA_CLIENTE' and cliente_id=(select id from cliente) and total=30.00"));
                assertEquals(2,scalar(connection,"select count(*) from documento where tipo='APERTURA_DEUDA_PROVEEDOR' and proveedor_id=(select id from proveedor) and total=50.00"));
                assertEquals(2,scalar(connection,"select count(*) from documento where estado='HISTORICO' and cliente_id=(select id from cliente)"));
                assertEquals(2,scalar(connection,"select count(*) from documento where estado='HISTORICO' and proveedor_id=(select id from proveedor)"));
                assertEquals(4,scalar(connection,"select count(*) from documento_linea where producto_id is not null"));
                new MigrationRunLedger().verifySource(connection,migration,company,store,MigrationSourceExpectations.freeze(session,plan));
                if(attempt==0) {
                    connection.rollback(); assertEquals(0,scalar(connection,"select count(*) from cliente"));
                    assertEquals(0,scalar(connection,"select count(*) from miembro"));
                    start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan));
                }
            }
            connection.rollback();
        }
    }

    @Test void blocksAmbiguousBalancesEconomicPoliciesAndAddressOverflowBeforeAnyWrite() throws Exception {
        for (int kind=0;kind<3;kind++) {
            try (var session=new DesktopMigrationSession()) {
                session.open(source(kind==0,kind==1,kind==2?50:1));
                var plan=plan(session);
                var safety=DesktopPartyImportSafety.inspect(session,plan,DesktopPartyReviews.inspect(session,plan),DesktopPartyOmissions.inspect(session,plan));
                String expected=kind==0?"PARTY_REVIEW_LOYALTY_BALANCE_CONFLICT":kind==1?"PARTY_REVIEW_ECONOMIC_STATE_CONFLICT":"PARTY_ADDRESS_BOOK_LIMIT_EXCEEDED";
                assertTrue(safety.issues().contains(expected),safety.issues().toString());
                assertEquals(expected,assertThrows(IllegalArgumentException.class,safety::requireSafe).getMessage());
            }
        }
    }

    @Test void individualEditsKeepSeparateSourceIdentitiesAndSafetyRejectsBeforeFirstInsert() throws Exception {
        try(var database=new DesktopImportPostgreSqlTestSupport();var connection=database.connection();
                var session=new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();
            initializeStore(connection,company,store);session.open(source(false,false,1));
            var plan=plan(session);
            ((tools.jackson.databind.node.ObjectNode)plan).set("partyReviews",json.readTree("""
                    [{"members":["cliente:1"],"primary":"cliente:1","legalName":"Edited individually one","documentType":"OTRO","documentNumber":"EDIT1"},
                     {"members":["cliente:2"],"primary":"cliente:2","legalName":"Edited individually two","documentType":"OTRO","documentNumber":"EDIT2"},
                     {"members":["proveedor:1","proveedor:2"],"primary":"proveedor:2","legalName":"Supplier","documentType":"OTRO","documentNumber":"SUPPLIER"}]
                    """));
            connection.setAutoCommit(false);
            start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan));
            // The two independent customers must not steal one membership card from each other.
            assertEquals("PARTY_MEMBERSHIP_CARD_COLLISION",assertThrows(IllegalArgumentException.class,
                    ()->new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,null)).getMessage());
            assertEquals(0,scalar(connection,"select count(*) from cliente"));
            assertEquals(0,scalar(connection,"select count(*) from migracion_correspondencia"));
            connection.rollback();
        }
        // Minimal independent edits with no conflicting membership.
        try(var database=new DesktopImportPostgreSqlTestSupport();var connection=database.connection();
                var session=new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();initializeStore(connection,company,store);
            var one=new LinkedHashMap<>(MasterDataTestFixtures.customer("1"));one.put("CIF","ORIGINAL");
            var two=new LinkedHashMap<>(MasterDataTestFixtures.customer("2"));two.put("CIF","ORIGINAL");
            Path source=temporary.resolve("singleton.BHB");MasterDataTestFixtures.createArchive(source,Map.of("cliente",List.of(one,two)));session.open(source);
            var plan=json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[],"partyReviews":[
                     {"members":["cliente:1"],"primary":"cliente:1","legalName":"Edited individually one","documentType":"OTRO","documentNumber":"EDIT1"},
                     {"members":["cliente:2"],"primary":"cliente:2","legalName":"Edited individually two","documentType":"OTRO","documentNumber":"EDIT2"}]}
                    """.formatted(session.sourceSha256()));
            connection.setAutoCommit(false);start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan));
            new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,null);
            assertEquals(2,scalar(connection,"select count(*) from cliente where nombre_fiscal like 'Edited individually%' and numero_documento in ('EDIT1','EDIT2')"));
            assertEquals(2,scalar(connection,"select count(distinct identificador_destino) from migracion_correspondencia where entidad_destino='CLIENTE'"));
            connection.rollback();
        }
    }

    private JsonNode plan(DesktopMigrationSession session) throws Exception {
        return json.readTree("""
            {"version":1,"sourceSha256":"%s","partyReviews":[
              {"members":["cliente:1","cliente:2"],"primary":"cliente:2","legalName":"Unified customer","documentType":"OTRO","documentNumber":"CUSTOMER-EDITED"},
              {"members":["proveedor:1","proveedor:2"],"primary":"proveedor:2","legalName":"Unified supplier","documentType":"OTRO","documentNumber":"SUPPLIER-EDITED"}
            ],"rules":[
              {"id":"ct","table":"cliente","type":"FIELD_MAPPING","targetField":"targetDocumentType","constantValue":"OTRO"},
              {"id":"st","table":"proveedor","type":"FIELD_MAPPING","targetField":"targetDocumentType","constantValue":"OTRO"},
              {"id":"id","table":"articulo","type":"PRODUCT_IDENTIFIER","mode":"KEEP"},
              {"id":"tax","table":"articulo","type":"FIELD_MAPPING","targetField":"targetTaxesIncluded","constantValue":"true"},
              {"id":"points","table":"punto","type":"POINTS_TO_LOYALTY","pointsField":"Saldo","customerField":"ClienteID","pointsPerUnit":"20","eurosPerUnit":"1","destination":"LOYALTY"}
            ]}
            """.formatted(session.sourceSha256()));
    }

    private Path source(boolean ambiguousBalance,boolean conflictingPolicy,int branches) throws Exception {
        Map<String,List<Map<String,String>>> tables=new LinkedHashMap<>();
        tables.put("ivatipo",List.of(MasterDataTestFixtures.vatType("01")));
        tables.put("articuloclase",List.of(MasterDataTestFixtures.category("10","01")));
        tables.put("almacen",List.of(MasterDataTestFixtures.warehouse("01")));
        var customers=new ArrayList<Map<String,String>>(); var suppliers=new ArrayList<Map<String,String>>();
        for(int i=1;i<=2;i++) {
            var customer=new LinkedHashMap<>(MasterDataTestFixtures.customer(""+i));
            customer.put("CIF","ORIGINAL-C"); customer.put("Domicilio","Customer "+i);
            customer.put("SerSocio","1");customer.put("TarjetaSocioID","CARD-1");
            if(conflictingPolicy&&i==2)customer.put("Descuento","10.00"); customers.add(customer);
            var supplier=new LinkedHashMap<>(MasterDataTestFixtures.supplier("1"+i));
            supplier.put("CIF","ORIGINAL-S");supplier.put("Domicilio","Supplier "+i);supplier.put("PersonaContacto","Same contact");suppliers.add(supplier);
        }
        tables.put("cliente",customers);tables.put("proveedor",suppliers);
        var customerBranches=new ArrayList<Map<String,String>>();
        for(int i=1;i<=branches;i++)customerBranches.add(branch("1","B"+i,"Customer branch "+i));
        tables.put("clientesucursal",customerBranches);tables.put("proveedorsucursal",List.of(branch("11","B1","Supplier branch")));
        var product=new LinkedHashMap<>(MasterDataTestFixtures.product("P1","BAR1","11","10"));product.put("Oferta","0");
        tables.put("articulo",List.of(product));
        tables.put("punto",List.of(Map.of("ClienteID","1","Saldo","20.0000"),Map.of("ClienteID","2","Saldo",ambiguousBalance?"20.0000":"0.0000")));
        var debts=new ArrayList<Map<String,String>>();var tickets=new ArrayList<Map<String,String>>();var lines=new ArrayList<Map<String,String>>();
        var supplierDebts=new ArrayList<Map<String,String>>();var purchases=new ArrayList<Map<String,String>>();var purchaseLines=new ArrayList<Map<String,String>>();
        for(int i=1;i<=2;i++) {
            var debt=LegacyOpeningDebtPlanTest.source("ticketsincobrado","10"+i,"50.00","20.00").values();debt.put("EmpresaID",""+i);debts.add(debt);
            tickets.add(HistoricalDocumentTestFixtures.ticket("T"+i,"2026-08-20",""+i,"12.3400","12.3400","1","","0"));
            var line=new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("T"+i,"P1","Product","1.0000","12.3400"));line.put("SubTotal","12.3400");lines.add(line);
            var supplierDebt=LegacyOpeningDebtPlanTest.source("otrosinpagado","20"+i,"70.00","20.00").values();supplierDebt.put("EmpresaID","1"+i);supplierDebts.add(supplierDebt);
            purchases.add(HistoricalDocumentTestFixtures.document("A"+i,"2026-08-20","1"+i,"7.0000","1"));
            var purchaseLine=new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("A"+i,"P1","Product","1.0000","7.0000"));purchaseLine.put("SubTotal","7.0000");purchaseLines.add(purchaseLine);
        }
        tables.put("ticketsincobrado",debts);tables.put("ticket",tickets);tables.put("ticketarticulo",lines);
        tables.put("otrosinpagado",supplierDebts);tables.put("albaranproveedor",purchases);tables.put("albaranproveedorarticulo",purchaseLines);
        Path archive=temporary.resolve("reviews-"+UUID.randomUUID()+".BHB");MasterDataTestFixtures.createArchive(archive,tables);return archive;
    }
    private static Map<String,String> branch(String party,String id,String address) {
        return Map.of("EmpresaID",party,"SucursalID",id,"Domicilio",address,"CodigoPostal","35000","Poblacion","City","Provincia","Province","CountryID","ES","Telefono","123","Email","branch@example.test","Observacion","Branch notes");
    }
}
