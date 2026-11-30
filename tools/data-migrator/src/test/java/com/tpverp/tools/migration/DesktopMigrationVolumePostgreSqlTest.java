package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.scalar;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Explicit, bounded volume rehearsal with generated business data; never the customer's backup. */
@EnabledIfEnvironmentVariable(named="TPV_MIGRATION_VOLUME_TEST", matches="1")
class DesktopMigrationVolumePostgreSqlTest {
    @TempDir Path directory;

    @Test void simulatesAndImportsTenThousandUsableProductsAndTheirQuantities() throws Exception {
        long started = System.nanoTime();
        var json = JsonMapper.builder().build();
        Path archive = DesktopImportPostgreSqlTest.createSource(directory.resolve("synthetic-volume.BHB"), 10_000);
        try (var session = new DesktopMigrationSession(); var database = new DesktopImportPostgreSqlTestSupport();
                var connection = database.connection()) {
            session.open(archive);
            var plan = json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[
                      {"id":"tax","table":"articulo","type":"FIELD_MAPPING","targetField":"targetTaxesIncluded","constantValue":"true"},
                      {"id":"offer","table":"articulo","type":"FIELD_MAPPING","targetField":"targetPriceUseMode","constantValue":"OFFER_PRICE"},
                      {"id":"start","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferStartsOn","constantValue":"2026-08-20"},
                      {"id":"points","table":"punto","type":"POINTS_TO_LOYALTY","pointsField":"Saldo","customerField":"ClienteID",
                       "pointsPerUnit":"20","eurosPerUnit":"1","destination":"LOYALTY"}
                    ]}
                    """.formatted(session.sourceSha256()));
            var resolutions = json.valueToTree(session.resolutions());
            for (var item : resolutions.path("parties")) {
                ((ObjectNode) item).put("resolvedDocumentType", "OTRO");
                ((ObjectNode) item).put("resolvedDocumentNumber", "SYNTHETIC-" + item.path("kind").asText() + "-" + item.path("sourceId").asText());
            }
            assertThat(json.valueToTree(session.simulate(plan, resolutions)).path("accepted").asBoolean()).isTrue();
            var expected = MigrationSourceExpectations.freeze(session, plan);
            assertThat(expected.sourceCounts()).containsEntry("PRODUCTOS", 10_000L).containsEntry("ESTADO_EXISTENCIAS", 10_001L);
            UUID company = UUID.randomUUID(), store = UUID.randomUUID(), migration = UUID.randomUUID();
            DesktopImportPostgreSqlTest.initializeStore(connection, company, store);
            connection.setAutoCommit(false);
            DesktopImportPostgreSqlTest.start(connection, migration, company, store, session.sourceSha256(), session.planSha256(plan));
            new DesktopMasterImportWriter(connection, migration, company, store).write(session, plan, resolutions);
            new DesktopDebtImportWriter(connection, migration, company, store).write(session, plan);
            new DesktopHistoryImportWriter(connection, migration, company, store).write(session, plan);
            var ledger = new MigrationRunLedger();
            ledger.verifySource(connection, migration, company, store, expected);
            ledger.finish(connection, migration, company, store);
            connection.commit();
            assertThat(scalar(connection, "select count(*) from producto where activo")).isEqualTo(10_000);
            assertThat(scalar(connection, "select count(*) from producto_identificador")).isEqualTo(20_000);
            assertThat(scalar(connection, "select count(*) from producto_precio")).isEqualTo(40_000);
            assertThat(scalar(connection, "select count(*) from existencia")).isEqualTo(10_000);
            assertThat(scalar(connection, "select count(*) from producto_proveedor")).isEqualTo(10_000);
            assertThat(scalar(connection, """
                    select count(*) from producto p join producto_identificador i on i.producto_id=p.id and i.tipo='CODIGO'
                      join producto_precio r on r.producto_id=p.id and r.tarifa='VENTA'
                      join existencia e on e.producto_id=p.id where i.valor='P00010000' and r.importe=12.34 and e.cantidad=3
                    """)).isEqualTo(1);
            assertThat(scalar(connection, "select count(*) from existencia where cantidad=-2.5")).isEqualTo(1);
            assertThat(scalar(connection, "select count(*) from tienda where migracion_datos->>'estado'='COMPLETADA'")).isEqualTo(1);
            System.out.printf("SYNTHETIC_VOLUME_OK products=10000 stock=10000 prices=40000 identifiers=20000 elapsedMs=%d%n",
                    (System.nanoTime()-started)/1_000_000);
        }
    }
}
