package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

/** Synthetic archive and disposable test schema; verifies real NULLs, links and rollback/retry. */
class DesktopPendingPartyPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @ParameterizedTest @ValueSource(ints = {3, 4, 260})
    void importsAbsentAndIncorrectDocumentsAsDistinctOperationalPartiesAndKeepsEveryLink(int customerCount) throws Exception {
        Path source = createSource(temporary.resolve("pending-parties.BHB"), 1, true, true, products -> {}, tables -> {
            var customers = new ArrayList<Map<String, String>>();
            for (var original : tables.get("cliente")) {
                var row = new LinkedHashMap<>(original);
                row.put("CIF", customerCount == 4 ? "REPEATED MISTAKE" : " - - "); row.put("NumeroIVA", ""); row.put("NombreES", "Same name"); customers.add(row);
            }
            var invalid = new LinkedHashMap<>(MasterDataTestFixtures.customer("0003"));
            invalid.put("CIF", "12345678A"); invalid.put("NombreES", "Same name"); customers.add(invalid);
            for (int i = 4; i <= customerCount; i++) {
                var extra = new LinkedHashMap<>(MasterDataTestFixtures.customer("%04d".formatted(i)));
                extra.put("CIF", ""); extra.put("NumeroIVA", ""); extra.put("NombreES", "Same name"); customers.add(extra);
            }
            tables.put("cliente", customers);
            var supplier = new LinkedHashMap<>(tables.get("proveedor").getFirst());
            supplier.put("CIF", ""); supplier.put("NumeroIVA", "");
            var invalidSupplier = new LinkedHashMap<>(MasterDataTestFixtures.supplier("0008"));
            invalidSupplier.put("CIF", "B00000001");
            tables.put("proveedor", List.of(supplier, invalidSupplier));
        });
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store); session.open(source);
            var plan = new DesktopGatewayFreshInstallationPostgreSqlTest().plan(session.sourceSha256());
            if (customerCount == 4) {
                assertFalse(json.valueToTree(session.simulate(plan, null)).path("accepted").asBoolean());
                ((tools.jackson.databind.node.ObjectNode) plan).set("partyReviews", json.valueToTree(List.of(
                        Map.of("primary", "cliente:1", "members", List.of("cliente:1"), "legalName", "Same name", "documentType", "", "documentNumber", ""),
                        Map.of("primary", "cliente:2", "members", List.of("cliente:2"), "legalName", "Same name", "documentType", "", "documentNumber", ""))));
            }
            assertTrue(session.resolutions(plan).parties().isEmpty());
            var simulation = json.valueToTree(session.simulate(plan, null));
            assertTrue(simulation.path("accepted").asBoolean(), simulation.toString());
            var expected = MigrationSourceExpectations.freeze(session, plan);
            connection.setAutoCommit(false);
            for (int attempt = 0; attempt < 2; attempt++) {
                start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
                new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, null);
                new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
                new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
                assertEquals(customerCount, scalar(connection, "select count(*) from cliente where nombre_fiscal='Same name'"));
                assertEquals(customerCount, scalar(connection, "select count(*) from customer_identity_queue q join cliente c on c.id=q.customer_id where q.company_id=c.empresa_id and q.store_id=c.client_code_store_id"));
                assertEquals(customerCount - 1, scalar(connection, "select count(*) from cliente where tipo_documento is null and numero_documento is null"));
                assertEquals(1, scalar(connection, "select count(*) from cliente where tipo_documento is null and numero_documento='12345678A' and observaciones like '%CIF original: 12345678A%'"));
                assertEquals(2, scalar(connection, "select count(*) from cliente where numero_documento is null and observaciones like '%CIF original: "
                        + (customerCount == 4 ? "REPEATED MISTAKE" : " - -") + "%'"));
                assertEquals(1, scalar(connection, "select count(*) from proveedor where tipo_documento is null and numero_documento is null"));
                assertEquals(1, scalar(connection, "select count(*) from proveedor where tipo_documento is null and numero_documento='B00000001'"));
                assertEquals(customerCount + 2, scalar(connection, "select count(distinct identificador_destino) from migracion_correspondencia where entidad_destino in ('CLIENTE','PROVEEDOR')"));
                assertEquals(1, scalar(connection, "select count(*) from documento where estado='HISTORICO' and cliente_id is not null"));
                assertEquals(1, scalar(connection, "select count(*) from documento where tipo='APERTURA_DEUDA_CLIENTE' and cliente_id is not null and total=30"));
                assertEquals(1, scalar(connection, "select count(*) from documento where tipo='APERTURA_DEUDA_PROVEEDOR' and proveedor_id is not null and total=50"));
                assertEquals(1, scalar(connection, "select count(*) from miembro where member_balance=1.05"));
                assertEquals(1, scalar(connection, "select count(*) from producto_proveedor pp join proveedor p on p.id=pp.proveedor_id where p.numero_documento is null"));
                assertEquals(customerCount, scalar(connection, "select count(*) from cliente where client_id ~ '^C-001-[0-9]{6}$'"));
                assertEquals(2, scalar(connection, "select count(*) from proveedor where supplier_id ~ '^S-[0-9]{6}$'"));
                var ledger = new MigrationRunLedger(); ledger.verifySource(connection, migration, company, store, expected);
                ledger.finish(connection, migration, company, store, List.of());
                if (attempt == 0) {
                    connection.rollback(); assertEquals(0, scalar(connection, "select count(*) from cliente"));
                    assertEquals(0, scalar(connection, "select count(*) from customer_identity_queue"));
                    assertEquals(0, scalar(connection, "select count(*) from documento"));
                } else connection.commit();
            }
            assertEquals(customerCount, scalar(connection, "select count(*) from cliente"));
            assertEquals(1, scalar(connection, "select count(*) from tienda where migracion_datos is not null"));
        }
    }
}
