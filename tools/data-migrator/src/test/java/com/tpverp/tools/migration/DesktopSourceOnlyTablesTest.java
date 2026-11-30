package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopSourceOnlyTablesTest {
    @TempDir Path directory;
    final JsonMapper json = JsonMapper.builder().build();

    ObjectNode plan(String hash) {
        var plan = json.createObjectNode(); plan.put("version",1); plan.put("sourceSha256",hash); plan.putArray("rules");
        return plan;
    }
    void select(ObjectNode plan, String... names) { plan.set("sourceOnlyTables",json.valueToTree(List.of(names))); }
    Path archive(Map<String,List<Map<String,String>>> extra) throws Exception {
        var tables = new LinkedHashMap<String,List<Map<String,String>>>();
        for (String required : List.of("ivatipo","almacen","articuloclase","cliente","proveedor","articulo","stock","vale","punto"))
            tables.put(required,List.of());
        DesktopSourceOnlyTables.ALLOWED.stream().sorted().forEach(table -> tables.put(table,List.of(Map.of("Name","one"),Map.of("Name","two"))));
        tables.putAll(extra);
        Path file = directory.resolve("source.BHB");
        StringBuilder schema = new StringBuilder("<Root><DBVersion>3.30</DBVersion>");
        var entries = new LinkedHashMap<String,String>();
        tables.forEach((table,rows) -> {
            List<String> columns = rows.isEmpty() ? List.of("Name") : rows.getFirst().keySet().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
            schema.append("<Table Name=\"").append(table).append("\" CreateSQL=\"CREATE TABLE ").append(table).append(" (")
                    .append(String.join(",",columns.stream().map(column -> column+" varchar(255)").toList())).append(")\"/>");
            StringBuilder values = new StringBuilder();
            rows.forEach(row -> values.append(String.join(",",columns.stream().map(row::get).toList())).append("\r\n"));
            entries.put(table+".dat",values.toString());
        });
        entries.put("STRU.XML",schema.append("</Root>").toString());
        try (var output = new org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(file.toFile())) {
            for (var item : entries.entrySet()) {
                byte[] bytes=item.getValue().getBytes(StandardCharsets.UTF_8);
                var entry=new org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry();
                entry.setName(item.getKey()); entry.setSize(bytes.length);
                output.putArchiveEntry(entry); output.write(bytes); output.closeArchiveEntry();
            }
        }
        return file;
    }

    @Test void onlyExplicitPerCopySelectionReplacesUnmappedBlockersAndKeepsEverySourceRowVisible() throws Exception {
        Path file = archive(Map.of()); byte[] original = Files.readAllBytes(file);
        try (var session = new DesktopMigrationSession(json)) {
            session.open(file); ObjectNode plan = plan(session.sourceSha256());
            JsonNode blocked = json.valueToTree(session.simulate(plan,null));
            assertThat(blocked.path("accepted").asBoolean()).isFalse();
            for (String table : DesktopSourceOnlyTables.ALLOWED)
                assertThat(blocked.path("issues").toString()).contains("UNMAPPED_TABLE_"+table.toUpperCase(java.util.Locale.ROOT));
            select(plan,DesktopSourceOnlyTables.ALLOWED.stream().sorted().toArray(String[]::new));
            JsonNode allowed = json.valueToTree(session.simulate(plan,null));
            assertThat(allowed.path("accepted").asBoolean()).as(allowed.toString()).isTrue();
            assertThat(allowed.at("/counts/sourceOnlyRows").asLong()).isEqualTo(12);
            assertThat(allowed.at("/counts/sourceOnlyTables").asInt()).isEqualTo(6);
            assertThat(allowed.path("sourceOnlyTables")).hasSize(6);
            assertThat(allowed.path("issues").toString()).doesNotContain("UNMAPPED_TABLE_");
            for (JsonNode issue : allowed.path("issues")) {
                assertThat(issue.path("severity").asText()).isEqualTo("WARNING");
                assertThat(issue.path("code").asText()).startsWith("SOLO_ORIGEN_");
                assertThat(issue.path("count").asInt()).isEqualTo(2);
                assertThat(issue.path("locationPrecision").asText()).isEqualTo("TABLE");
            }
            for (String table : DesktopSourceOnlyTables.ALLOWED) {
                var rows = json.valueToTree(session.dispatch("ROWS",json.valueToTree(Map.of("table",table,"plan",plan))));
                assertThat(rows.path("total").asInt()).isEqualTo(2);
                assertThat(rows.at("/rows/0/source/Name").asText()).isEqualTo("one");
            }
            assertThat(allowed.at("/manifest/plan/sourceOnlyTables")).isEqualTo(plan.path("sourceOnlyTables"));
            plan.remove("sourceOnlyTables");
            assertThat(json.valueToTree(session.simulate(plan,null)).path("simulationSha256")).isEqualTo(blocked.path("simulationSha256"));
        }
        assertThat(Files.readAllBytes(file)).isEqualTo(original);
    }

    @Test void partialSelectionLeavesAllOtherTablesDebtAndStockGuardsUntouched() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("currencyrate",List.of(Map.of("Name","unmapped")),
                    "unknown_table",List.of(Map.of("Name","unreviewed")),
                    "stockentrada",List.of(Map.of("DocumentoNo","movement")),
                    "clientediariototal",List.of(Map.of("ClienteID","1","Total","15")))));
            ObjectNode plan = plan(session.sourceSha256()); select(plan,"country");
            var simulated = json.valueToTree(session.simulate(plan,null));
            assertThat(simulated.path("accepted").asBoolean()).isFalse();
            assertThat(simulated.path("issues").toString()).contains("UNMAPPED_TABLE_DOCUMENTONO","UNMAPPED_TABLE_CURRENCYRATE",
                    "SOURCE_TABLE_UNREVIEWED_UNKNOWN_TABLE","STOCK_SNAPSHOT_REQUIRES_VERIFICATION","DEBT_DAILY_BALANCE_REQUIRES_RECONCILIATION")
                    .doesNotContain("UNMAPPED_TABLE_COUNTRY");
            assertThatThrownBy(session::verifyStockSnapshot).hasMessage("STOCK_SNAPSHOT_REQUIRES_VERIFICATION");
        }
    }

    @Test void rejectsNonLiteralUnknownProtectedDuplicateAndMalformedAuthorizations() {
        var transform = new DesktopMigrationTransform();
        for (String raw : List.of("null","{}","true","\"country\"","[1]","[null]","[\"Country\"]","[\" country\"]",
                "[\"country\",\"country\"]","[\"stock\"]","[\"clientediariototal\"]","[\"articulo\"]","[\"anything\"]")) {
            ObjectNode plan = plan("A".repeat(64)); plan.set("sourceOnlyTables",json.readTree(raw));
            assertThatThrownBy(() -> transform.validatePlan(plan,"A".repeat(64),Map.of())).isInstanceOf(IllegalArgumentException.class);
        }
        ObjectNode wrongCopy = plan("B".repeat(64)); select(wrongCopy,"country");
        assertThatThrownBy(() -> transform.validatePlan(wrongCopy,"A".repeat(64),Map.of())).hasMessage("PLAN_SOURCE_MISMATCH");
        ObjectNode old = plan("A".repeat(64)); assertThatCode(() -> transform.validatePlan(old,"A".repeat(64),Map.of())).doesNotThrowAnyException();
        select(old); assertThatCode(() -> transform.validatePlan(old,"A".repeat(64),Map.of())).doesNotThrowAnyException();
    }

    @Test void authorizationIsHashedWithoutChangingLegacyCanonicalPlanDigests() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of())); ObjectNode plan = plan(session.sourceSha256());
            String canonical = "{\"rules\":[],\"sourceSha256\":\""+session.sourceSha256()+"\",\"version\":1}";
            assertThat(session.planSha256(plan)).isEqualTo(MigrationImportSql.sha256(canonical.getBytes(StandardCharsets.UTF_8)));
            String legacy = session.planSha256(plan);
            select(plan); assertThat(session.planSha256(plan)).isNotEqualTo(legacy);
            assertThat(json.valueToTree(session.simulate(plan,null)).path("accepted").asBoolean()).isFalse();
            select(plan,"country"); String first = session.planSha256(plan);
            select(plan,"documentono"); assertThat(session.planSha256(plan)).isNotEqualTo(first);
            ObjectNode reordered = json.createObjectNode(); reordered.set("rules",plan.path("rules"));
            reordered.set("sourceOnlyTables",plan.path("sourceOnlyTables")); reordered.set("sourceSha256",plan.path("sourceSha256")); reordered.put("version",1);
            assertThat(session.planSha256(reordered)).isEqualTo(session.planSha256(plan));
            plan.put("sourceSha256","B".repeat(64));
            assertThatThrownBy(() -> session.simulate(plan,null)).hasMessage("PLAN_SOURCE_MISMATCH");
        }
    }

    @Test void atomicPostgresReceiptPersistsAndRecoversAuditedSourceOnlyCountsWithoutMappings() throws Exception {
        try (var database = new DesktopImportPostgreSqlTestSupport(); var connection = database.connection();
                var session = new DesktopMigrationSession(json)) {
            var company=java.util.UUID.randomUUID(); var store=java.util.UUID.randomUUID(); var migration=java.util.UUID.randomUUID();
            DesktopImportPostgreSqlTest.initializeStore(connection,company,store);
            session.open(archive(Map.of())); var plan=plan(session.sourceSha256());
            select(plan,DesktopSourceOnlyTables.ALLOWED.stream().sorted().toArray(String[]::new));
            var simulation=json.valueToTree(session.simulate(plan,null));
            assertThat(simulation.path("accepted").asBoolean()).isTrue();
            var audit=DesktopSourceOnlyTables.audit(simulation.path("sourceOnlyTables"));
            connection.setAutoCommit(false); var ledger=new MigrationRunLedger();
            ledger.start(connection,migration,company,store,session.sourceSha256(),session.planSha256(plan),simulation.path("simulationSha256").asText(),null);
            new DesktopMasterImportWriter(connection,migration,company,store).write(session,plan,json.valueToTree(session.resolutions()));
            new DesktopDebtImportWriter(connection,migration,company,store).write(session,plan);
            new DesktopHistoryImportWriter(connection,migration,company,store).write(session,plan);
            ledger.verifySource(connection,migration,company,store,MigrationSourceExpectations.freeze(session,plan));
            assertThat(DesktopImportPostgreSqlTest.scalar(connection,"select count(*) from migracion_correspondencia")).isZero();
            var receipt=ledger.finish(connection,migration,company,store,audit);
            assertThat(receipt.get("sourceOnlyTables")).isEqualTo(audit);
            connection.commit();
            try (var query=connection.prepareStatement("select migracion_datos::text from tienda where id=?")) {
                query.setObject(1,store);
                try (var rows=query.executeQuery()) {
                    assertThat(rows.next()).isTrue(); var stored=json.readTree(rows.getString(1));
                    var recovered=json.valueToTree(DesktopReceiptRecovery.decode(stored,company,store,session.sourceSha256(),session.planSha256(plan),migration.toString()));
                    assertThat(recovered.path("status").asText()).isEqualTo("CONFIRMED");
                    assertThat(recovered.at("/receipt/sourceOnlyTables")).isEqualTo(json.valueToTree(audit));
                }
            }
        }
    }
}
