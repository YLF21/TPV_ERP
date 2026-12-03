package com.tpverp.tools.migration;

import static com.tpverp.tools.migration.DesktopAddressFieldOmissionFixture.*;
import static com.tpverp.tools.migration.DesktopImportPostgreSqlTest.*;
import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Path;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Synthetic BHB only, disposable schema, real writer + ledger, rollback/retry. */
class DesktopAddressFieldOmissionPostgreSqlTest {
    @TempDir Path temporary;

    @Test void reloadsSimulatedArtifactAndWritesNullOnlyInAuthorizedComponentsWithReconciliationAndRetry() throws Exception {
        try(var database=new DesktopImportPostgreSqlTestSupport();var connection=database.connection();var session=new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();
            initializeStore(connection,company,store);session.open(archive(temporary.resolve("source.BHB")));
            for(boolean merge:new boolean[]{false,true}) {
                JsonNode plan=plan(session,true,merge);
                JsonNode simulation=JSON.valueToTree(session.simulate(plan,null));
                assertTrue(simulation.path("accepted").asBoolean(),simulation.toString());
                // The writer consumes the exact plan artifact exported by this simulation.
                JsonNode artifact=JSON.readTree(JSON.writeValueAsBytes(simulation.path("manifest")));
                JsonNode reloaded=artifact.path("plan");
                assertEquals(simulation.path("planSha256").asText(),session.planSha256(reloaded));
                connection.setAutoCommit(false);
                for(int attempt=0;attempt<2;attempt++) {
                    new MigrationRunLedger().start(connection,migration,company,store,session.sourceSha256(),
                            session.planSha256(reloaded),simulation.path("simulationSha256").asText(),null);
                    var expected=MigrationSourceExpectations.freeze(session,reloaded);
                    new DesktopMasterImportWriter(connection,migration,company,store).write(session,reloaded,null);
                    new DesktopDebtImportWriter(connection,migration,company,store).write(session,reloaded);
                    new DesktopHistoryImportWriter(connection,migration,company,store).write(session,reloaded);
                    assertEquals(merge?3:4,scalar(connection,"select count(*) from cliente"));
                    assertEquals(1,scalar(connection,"select count(*) from proveedor"));
                    if(!merge) assertEquals(1,scalar(connection,"select count(*) from cliente where numero_documento='SOURCE-232' and pais is null and codigo_postal='35138' and direccion='Street 232' and addresses_json->0->'address'->'country'='null'::jsonb"));
                    assertEquals(1,scalar(connection,"select count(*) from cliente where numero_documento='SOURCE-307' and pais is null and codigo_postal='35139' and addresses_json->0->'address'->'country'='null'::jsonb"));
                    assertEquals(1,scalar(connection,"select count(*) from cliente where numero_documento='SOURCE-372' and pais='ES' and codigo_postal is null and addresses_json->0->'address'->'postalCode'='null'::jsonb"));
                    assertEquals(1,scalar(connection,"select count(*) from proveedor where pais is null and codigo_postal is null and direccion='Street 500' and jsonb_array_length(addresses_json)=2 and addresses_json->0->'address'->'country'='null'::jsonb and addresses_json->0->'address'->'postalCode'='null'::jsonb and addresses_json->1->'address'->'postalCode'='null'::jsonb"));
                    assertEquals(1,scalar(connection,"select count(*) from cliente where numero_documento='B00000000' and pais='ES' and codigo_postal='35140' and direccion='Street 400' and addresses_json->0->'address'->>'country'='ES' and addresses_json->0->'address'->>'postalCode'='35140' and jsonb_array_length(addresses_json)="+(merge?4:2)));
                    assertEquals(1,scalar(connection,"select count(*) from cliente c cross join lateral jsonb_array_elements(c.addresses_json) a where a->'address'->>'address'='Branch 232' and a->'address'->'postalCode'='null'::jsonb and a->'address'->'country'='null'::jsonb"));
                    assertEquals(0,scalar(connection,"select count(*) from cliente where addresses_json::text like '%ESPA%' or addresses_json::text like '%PLAYA DEL CURA%' or observaciones like '%ESPA%' or observaciones like '%PLAYA DEL CURA%'"));
                    assertEquals(0,scalar(connection,"select count(*) from proveedor where addresses_json::text like '%ESPA%' or addresses_json::text like '%PLAYA DEL CURA%'"));
                    assertEquals(4,scalar(connection,"select count(*) from migracion_correspondencia where entidad_destino='CLIENTE'"));
                    assertEquals(1,scalar(connection,"select count(*) from migracion_reconciliacion where ambito='CLIENTES' and registros_origen=4 and registros_importados=4 and registros_omitidos=0 and conforme"));
                    new MigrationRunLedger().verifySource(connection,migration,company,store,expected);
                    var receipt=new MigrationRunLedger().finish(connection,migration,company,store);
                    assertEquals(simulation.path("planSha256").asText(),receipt.get("planSha256"));
                    assertEquals(simulation.path("simulationSha256").asText(),receipt.get("simulationSha256"));
                    connection.rollback();
                    assertEquals(0,scalar(connection,"select count(*) from cliente"));
                    assertEquals(0,scalar(connection,"select count(*) from tienda where migracion_datos is not null"));
                }
            }
        }
    }

    @Test void noRuleAndStaleBranchAuthorizationFailBeforeAnyPartyInsert() throws Exception {
        try(var database=new DesktopImportPostgreSqlTestSupport();var connection=database.connection();var session=new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();
            initializeStore(connection,company,store);session.open(archive(temporary.resolve("source.BHB")));
            connection.setAutoCommit(false);
            for(boolean stale:new boolean[]{false,true}) {
                var plan=plan(session,stale,false);
                if(stale) ((ObjectNode)plan.path("rules").get(7)).put("expectedValue","CHANGED");
                start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan));
                assertThrows(IllegalArgumentException.class,()->new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,null));
                assertEquals(0,scalar(connection,"select count(*) from cliente"));
                assertEquals(0,scalar(connection,"select count(*) from proveedor"));
                assertEquals(0,scalar(connection,"select count(*) from migracion_correspondencia"));
                connection.rollback();
            }
        }
    }

    @Test void optionalCountryKeepsFiscalAndPrimaryAddressEqualAfterImportOnlyForBlankCustomers() throws Exception {
        try(var database=new DesktopImportPostgreSqlTestSupport();var connection=database.connection();var session=new DesktopMigrationSession()) {
            UUID company=UUID.randomUUID(),store=UUID.randomUUID(),migration=UUID.randomUUID();
            initializeStore(connection,company,store);session.open(archive(temporary.resolve("country-choice.BHB")));
            var selected=plan(session,true,false);
            selected.withObject("conversions").put("customerDefaultCountry","PT");
            JsonNode simulation=JSON.valueToTree(session.simulate(selected,null));
            assertTrue(simulation.path("accepted").asBoolean(),simulation.toString());
            assertEquals(2,simulation.at("/counts/customerDefaultCountryApplied").asInt());
            JsonNode reloaded=JSON.readTree(JSON.writeValueAsBytes(simulation.path("manifest"))).path("plan");
            assertEquals(simulation.path("planSha256").asText(),session.planSha256(reloaded));
            connection.setAutoCommit(false);
            start(connection,migration,company,store,session.sourceSha256(),session.planSha256(reloaded));
            new DesktopMasterImportWriter(connection,migration,company,store).write(session,reloaded,null);
            assertEquals(2,scalar(connection,"select count(*) from cliente where pais='PT'"));
            assertEquals(2,scalar(connection,"select count(*) from cliente where pais='ES'"));
            assertEquals(0,scalar(connection,"select count(*) from cliente where pais is distinct from addresses_json->0->'address'->>'country'"));
            assertEquals(1,scalar(connection,"select count(*) from proveedor where pais is null and addresses_json->0->'address'->'country'='null'::jsonb"));
            assertEquals(1,scalar(connection,"select count(*) from cliente c cross join lateral jsonb_array_elements(c.addresses_json) a where a->'address'->>'address'='Branch 232' and a->'address'->'country'='null'::jsonb"));
            connection.rollback();
        }
    }
}
