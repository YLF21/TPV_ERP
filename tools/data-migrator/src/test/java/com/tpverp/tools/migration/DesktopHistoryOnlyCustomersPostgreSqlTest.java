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

/** Synthetic archive and disposable test schema only; never a store database. */
class DesktopHistoryOnlyCustomersPostgreSqlTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void preservesInvoiceLinesTotalsOriginalIdentityAndAuditAcrossRollbackAndRetry() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            var fixture = new DesktopHistoryOnlyCustomersTest(); fixture.directory = temporary;
            var data = fixture.tables();
            var customer = fixture.customer(); customer.put("BancoCuentaNo", "NEVER_COPY_BANK");
            customer.put("Email", "never-copy@example.test"); customer.put("LoginPassword", "NEVER_COPY_ACCESS");
            data.put("cliente", List.of(customer));
            var invoice = new LinkedHashMap<>(data.get("factura").getFirst()); invoice.put("LineaTotal", "1");
            invoice.put("EmpresaNombre", "Nombre en factura"); data.put("factura", List.of(invoice));
            var line = new LinkedHashMap<>(HistoricalDocumentTestFixtures.line("F1", "", "Original line", "2.0000", "6.1700"));
            line.put("SubTotal", "12.3400"); data.put("facturaarticulo", List.of(line));
            data.put("facturaivatotal", List.of(HistoricalDocumentTestFixtures.invoiceTaxTotal("F1", "2026-08-20", "12.3400")));
            session.open(fixture.archive(data));
            var plan = fixture.plan(session, "[1]");
            var omissions = DesktopPartyOmissions.inspect(session, plan);
            var expected = MigrationSourceExpectations.freeze(session, plan);
            assertEquals(1L, expected.authorizedPartyOmissions().get("CLIENTES"));
            connection.setAutoCommit(false);
            for (int attempt = 0; attempt < 2; attempt++) {
                start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
                new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, json.valueToTree(session.resolutions(plan)));
                new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
                new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
                assertEquals(0, scalar(connection, "select count(*) from cliente"));
                assertEquals(0, scalar(connection, "select count(*) from customer_identity_queue"));
                assertEquals(0, scalar(connection, "select count(*) from migracion_correspondencia where tabla_origen='cliente'"));
                assertEquals(1, scalar(connection, """
                        select count(*) from documento where estado='HISTORICO' and cliente_id is null
                          and total=12.34 and origen_externo->>'tercero_tratamiento'='SOLO_HISTORICO'
                          and origen_externo->>'tercero_identidad_verificada'='false'
                          and origen_externo->>'tercero_nombre'='Nombre en factura'
                          and origen_externo->'tercero_fuente'->>'CIF'='ERRATA ORIGINAL'
                          and origen_externo->'tercero_fuente'->>'EmpresaID'='001'
                          and origen_externo->'fuente'->>'EmpresaID'='1'
                          and origen_externo->'fuente'->>'Total'='12.3400'
                          and jsonb_array_length(origen_externo->'impuestos')=1
                          and not (origen_externo->'tercero_fuente' ? 'BancoCuentaNo')
                          and not (origen_externo->'tercero_fuente' ? 'LoginPassword')
                          and not (origen_externo->'tercero_fuente' ? 'Email')
                        """));
                assertEquals(1, scalar(connection, """
                        select count(*) from documento_linea where cantidad=2 and precio_unitario=6.17 and total=12.34
                          and nombre='Original line' and origen_externo->'fuente'->>'SubTotal'='12.3400'
                        """));
                assertEquals(1, scalar(connection, """
                        select count(*) from migracion_reconciliacion where ambito='HISTORICO_VENTAS'
                          and registros_origen=1 and registros_importados=1 and registros_omitidos=0 and conforme
                        """));
                var ledger = new MigrationRunLedger(); ledger.verifySource(connection, migration, company, store, expected);
                var receipt = ledger.finish(connection, migration, company, store, List.of(), omissions.audit());
                assertEquals(omissions.audit(), receipt.get("sourceOnlyParties"));
                if (attempt == 0) {
                    connection.rollback();
                    assertEquals(0, scalar(connection, "select count(*) from documento"));
                    assertEquals(0, scalar(connection, "select count(*) from documento_linea"));
                    assertEquals(0, scalar(connection, "select count(*) from pg_class where relname='migracion_reconciliacion' and relnamespace=pg_my_temp_schema()"));
                    assertEquals(0, scalar(connection, "select count(*) from tienda where migracion_datos is not null"));
                } else connection.commit();
            }
            assertEquals(1, scalar(connection, "select count(*) from tienda where migracion_datos->'sourceOnlyParties'->>'historyOnlyCustomers'='1'"));
        }
    }

    @Test void economicEvidenceBlocksAtWriteBoundaryWithoutLosingBalancesOrCommittingAnything() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession()) {
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            initializeStore(connection, company, store);
            var fixture = new DesktopHistoryOnlyCustomersTest(); fixture.directory = temporary;
            var data = fixture.tables(); data.put("vale", List.of(Map.of("EmpresaID", "1", "Saldo", "7.50")));
            session.open(fixture.archive(data));
            var plan = fixture.plan(session, "[1]");
            connection.setAutoCommit(false);
            start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            assertEquals("PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK", assertThrows(IllegalArgumentException.class,
                    () -> new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, null)).getMessage());
            assertEquals("PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK", assertThrows(IllegalArgumentException.class,
                    () -> new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan)).getMessage());
            assertEquals(0, scalar(connection, "select count(*) from cliente"));
                assertEquals(0, scalar(connection, "select count(*) from customer_identity_queue"));
            assertEquals(0, scalar(connection, "select count(*) from documento"));
            connection.rollback();
            assertEquals(0, scalar(connection, "select count(*) from pg_class where relname='migracion_origen' and relnamespace=pg_my_temp_schema()"));
            assertEquals(0, scalar(connection, "select count(*) from tienda where migracion_datos is not null"));
            session.forEachTable("vale", plan, row -> assertEquals("7.50", row.source().get("Saldo")));
        }
    }
}
