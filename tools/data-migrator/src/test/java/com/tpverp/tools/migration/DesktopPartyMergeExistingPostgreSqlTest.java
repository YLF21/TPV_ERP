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

/** Synthetic backup, disposable schema only. Exercises the unchanged transactional import path. */
class DesktopPartyMergeExistingPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void crossGroupMergeRetainsDestinationAddressesEveryMappingDebtAndImmutableHistoryAfterRetry() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store); session.open(source(false));
            JsonNode plan = plan(session);
            connection.setAutoCommit(false);
            for (int attempt = 0; attempt < 2; attempt++) {
                start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
                new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, null);
                new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
                new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
                assertEquals(1, scalar(connection, "select count(*) from cliente"));
                assertEquals(1, scalar(connection, "select count(*) from cliente where nombre_fiscal='Existing destination' and numero_documento='B00000000' and direccion='Address C3'"));
                assertEquals(1, scalar(connection, "select count(*) from cliente where jsonb_array_length(addresses_json)=4 and addresses_json->0->'address'->>'address'='Address C3'"));
                assertEquals(1, scalar(connection, "select count(*) from cliente where addresses_json::text like '%Address C256%' and addresses_json::text like '%Address C4%' and addresses_json::text like '%Source branch%'"));
                assertEquals(3, scalar(connection, "select count(*) from migracion_correspondencia where entidad_destino='CLIENTE'"));
                assertEquals(1, scalar(connection, "select count(distinct identificador_destino) from migracion_correspondencia where entidad_destino='CLIENTE'"));
                assertEquals(3, scalar(connection, "select count(*) from documento where tipo='APERTURA_DEUDA_CLIENTE' and cliente_id=(select id from cliente) and total=30.00"));
                assertEquals(3, scalar(connection, "select count(*) from documento where estado='HISTORICO' and cliente_id=(select id from cliente) and total=12.34"));
                assertEquals(1, scalar(connection, "select count(*) from documento where estado='HISTORICO' and origen_externo->>'tercero_nombre'='Source C256'"));
                assertEquals(3, scalar(connection, "select count(*) from documento_linea where total=12.34 and origen_externo is not null"));
                new MigrationRunLedger().verifySource(connection, migration, company, store, MigrationSourceExpectations.freeze(session, plan));
                connection.rollback();
                assertEquals(0, scalar(connection, "select count(*) from cliente"));
                assertEquals(0, scalar(connection, "select count(*) from documento"));
                assertEquals(0, scalar(connection, "select count(*) from pg_class where relname='migracion_correspondencia' and relnamespace=pg_my_temp_schema()"));
            }
        }
    }

    @Test void crossGroupEconomicConflictStillRejectsBeforeFirstMasterInsert() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store); session.open(source(true));
            JsonNode plan = plan(session); connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            assertEquals("PARTY_REVIEW_ECONOMIC_STATE_CONFLICT", assertThrows(IllegalArgumentException.class,
                    () -> new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, null)).getMessage());
            assertEquals(0, scalar(connection, "select count(*) from cliente"));
            assertEquals(0, scalar(connection, "select count(*) from migracion_correspondencia"));
            connection.rollback();
        }
    }

    private JsonNode plan(DesktopMigrationSession session) {
        return json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(),
                "rules", List.of(Map.of("id", "ct", "table", "cliente", "type", "FIELD_MAPPING", "targetField", "targetDocumentType", "constantValue", "NIF")),
                "partyReviews", List.of(Map.of("mergeIntoExisting", true, "primary", "cliente:2", "members", List.of("cliente:1", "cliente:2", "cliente:3"),
                        "legalName", "Existing destination", "documentType", "CIF", "documentNumber", "B00000000"))));
    }

    private Path source(boolean economicConflict) throws Exception {
        var customers = new ArrayList<Map<String, String>>();
        var tickets = new ArrayList<Map<String, String>>();
        var lines = new ArrayList<Map<String, String>>();
        var debts = new ArrayList<Map<String, String>>();
        for (String id : List.of("256", "3", "4")) {
            var customer = new LinkedHashMap<>(MasterDataTestFixtures.customer(id));
            customer.put("CIF", id.equals("256") ? "MISTYPED" : "B00000000");
            customer.put("NombreES", "Source C" + id); customer.put("Domicilio", "Address C" + id); customer.put("CountryID", "ES");
            if (economicConflict && id.equals("256")) customer.put("Descuento", "10.00");
            customers.add(customer);
            tickets.add(HistoricalDocumentTestFixtures.ticket("T" + id, "2026-08-20", id, "12.3400", "12.3400", "1", "", "0"));
            var line = new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("T" + id, "P1", "Historical product", "1.0000", "12.3400"));
            line.put("SubTotal", "12.3400"); lines.add(line);
            var debt = LegacyOpeningDebtPlanTest.source("ticketsincobrado", "1" + id, "50.00", "20.00").values();
            debt.put("EmpresaID", id); debts.add(debt);
        }
        Path path = temporary.resolve("merge-" + UUID.randomUUID() + ".BHB");
        MasterDataTestFixtures.createArchive(path, Map.of("cliente", customers, "ticket", tickets, "ticketarticulo", lines, "ticketsincobrado", debts,
                "clientesucursal", List.of(Map.of("EmpresaID", "256", "SucursalID", "B1", "Domicilio", "Source branch", "CountryID", "ES"))));
        return path;
    }
}
