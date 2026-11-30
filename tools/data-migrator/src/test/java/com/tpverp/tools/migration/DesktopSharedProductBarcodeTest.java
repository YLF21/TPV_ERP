package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopSharedProductBarcodeTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();
    private static final String SHARED = "SHARED_PRODUCT_BARCODE_OMITTED";

    @Test void sharedBarsAreOmittedFromEveryCandidateWithoutRequestingOrApplyingAnOwner() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(false));
            var plan = plan(session);
            var inventory = json.valueToTree(session.resolutions());
            assertThat(inventory.path("productIdentifiers").size()).isEqualTo(2);
            assertThat(session.validatedResolution(inventory).productIdentifiers())
                    .allMatch(group -> group.selectedOwnerSourceId() == null);
            // Projection is already authoritative before SIMULATE, not a stale simulation side effect.
            assertProjection(session, plan);
            for (JsonNode proposal : new JsonNode[] {null, inventory}) {
                JsonNode simulation = json.valueToTree(session.simulate(plan, proposal));
                assertThat(simulation.path("accepted").asBoolean()).isTrue();
                assertThat(simulation.path("pendingResolutions").asLong()).isZero();
                JsonNode issue = issue(simulation, SHARED);
                assertThat(issue.path("count").asLong()).isEqualTo(2);
                assertThat(issue.path("countUnit").asText()).isEqualTo("GROUPS");
                assertThat(issue.path("severity").asText()).isEqualTo("WARNING");
                assertThat(issue.path("locations").size()).isEqualTo(4);
                assertThat(simulation.path("issues").toString()).doesNotContain("TECHNICIAN_RESOLUTIONS_REQUIRED");
                assertProjection(session, plan);
            }
            assertThat(MigrationSourceExpectations.freeze(session, plan).sourceCounts().get("IDENTIFICADORES_PRODUCTO"))
                    .isEqualTo(8); // Six primary codes plus the two unique secondary bars.
            ((ObjectNode) inventory.path("productIdentifiers").get(0)).put("selectedOwnerSourceId", "0001");
            JsonNode stale = json.valueToTree(session.simulate(plan, inventory));
            assertThat(stale.path("accepted").asBoolean()).isFalse();
            assertThat(issue(stale, "RESOLUTION_PRODUCT_OWNER_UNSUPPORTED").path("count").asLong()).isEqualTo(1);
            assertThat(issue(stale, SHARED).path("count").asLong()).isEqualTo(2);
            assertThatThrownBy(() -> session.validatedResolution(inventory)).hasMessage("RESOLUTION_PRODUCT_OWNER_UNSUPPORTED");

        }
    }

    private void assertProjection(DesktopMigrationSession session, JsonNode plan) {
        JsonNode rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "articulo", "plan", plan))));
        assertThat(rows.path("rows").size()).isEqualTo(6);
        for (int i = 0; i < 6; i++) {
            JsonNode row = rows.path("rows").get(i);
            assertThat(row.at("/result/targetCode").asText()).isEqualTo("000" + (i + 1));
            assertThat(row.at("/source/NombreES")).isEqualTo(row.at("/result/NombreES"));
            assertThat(row.at("/source/PrecioDetalle")).isEqualTo(row.at("/result/PrecioDetalle"));
            if (i < 4) {
                assertThat(row.at("/result/targetBarcode").isNull()).isTrue();
                assertThat(row.at("/source/CodigoBarra").asText()).isEqualTo(i < 2 ? "00999" : "00888");
                assertThat(row.path("issues").toString()).contains(SHARED);
            } else {
                assertThat(row.at("/result/targetBarcode").asText()).isEqualTo(i == 4 ? "00777" : "00666");
                assertThat(row.path("issues").toString()).doesNotContain(SHARED);
            }
        }
    }

    @Test void primaryCodeCollisionsStayBlockingAndAreNotClassifiedAsSharedBars() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(true));
            JsonNode simulation = json.valueToTree(session.simulate(plan(session), null));
            assertThat(simulation.path("accepted").asBoolean()).isFalse();
            assertThat(issue(simulation, "PRODUCT_IDENTIFIER_COLLISION").path("count").asLong()).isEqualTo(2);
            assertThat(issue(simulation, SHARED).path("count").asLong()).isEqualTo(1);
            JsonNode rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "articulo", "plan", plan(session)))));
            assertThat(rows.at("/rows/0/result/targetBarcode").asText()).isEqualTo("0002");
            assertThat(rows.at("/rows/1/result/targetBarcode").asText()).isEqualTo("00999");
        }
    }

    @Test void draftIdentifierMappingNeverPollutesSavedPlanAndPrimaryDuplicatesCannotBeOmitted() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            Path archive = archive(false);
            byte[] original = java.nio.file.Files.readAllBytes(archive);
            session.open(archive);
            var saved = plan(session);
            var draft = (ObjectNode) saved.deepCopy();
            draft.putArray("rules").addObject().put("id", "swap").put("table", "articulo")
                    .put("type", "PRODUCT_IDENTIFIER").put("mode", "SWAP");
            String savedBefore = saved.toString(), draftBefore = draft.toString();
            assertProjection(session, saved);
            var draftRows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "articulo", "plan", draft))));
            assertThat(draftRows.at("/rows/0/result/targetCode").asText()).isEqualTo("00999");
            assertThat(draftRows.at("/rows/0/result/targetBarcode").asText()).isEqualTo("0001");
            var simulation = json.valueToTree(session.simulate(draft, null));
            assertThat(simulation.path("accepted").asBoolean()).isFalse();
            assertThat(issue(simulation, "PRODUCT_IDENTIFIER_COLLISION").path("count").asLong()).isEqualTo(4);
            assertThat(simulation.path("issues").toString()).doesNotContain(SHARED);
            assertProjection(session, saved);
            assertThat(saved.toString()).isEqualTo(savedBefore);
            assertThat(draft.toString()).isEqualTo(draftBefore);
            assertThat(java.nio.file.Files.readAllBytes(archive)).isEqualTo(original);
        }
    }

    @Test void writerRejectsLegacyOwnerBeforeAnyWritesEvenWithoutGatewayValidation() throws Exception {
        Connection connection = mock(Connection.class);
        PreparedStatement statement = mock(PreparedStatement.class);
        ResultSet result = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(statement);
        when(statement.executeQuery()).thenReturn(result);
        when(result.next()).thenReturn(true);
        when(result.getString(1)).thenReturn("SHOP");
        when(result.getString(2)).thenReturn("UTC");
        when(result.getTimestamp(3)).thenReturn(Timestamp.from(Instant.EPOCH));
        var writer = new DesktopMasterImportWriter(connection, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        clearInvocations(connection, statement);
        var session = mock(DesktopMigrationSession.class);
        assertThatThrownBy(() -> writer.write(session, json.createObjectNode(), json.readTree("""
                {"productIdentifiers":[{"identifier":"00999","selectedOwnerSourceId":"0001"}]}
                """))).hasMessage("RESOLUTION_PRODUCT_OWNER_UNSUPPORTED");
        verifyNoInteractions(connection, statement);
    }

    private JsonNode plan(DesktopMigrationSession session) {
        return json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(), "rules", List.of(
                Map.of("id", "tax-included", "table", "articulo", "type", "FIELD_MAPPING", "constantValue", "true", "targetField", "targetTaxesIncluded"))));
    }

    private static JsonNode issue(JsonNode simulation, String code) {
        for (JsonNode issue : simulation.path("issues")) if (issue.path("code").asText().equals(code)) return issue;
        throw new AssertionError("Missing issue: " + code);
    }

    private Path archive(boolean crossPrimary) throws Exception {
        var tables = new LinkedHashMap<String, List<Map<String, String>>>();
        for (String table : List.of("cliente", "proveedor", "vale", "punto", "stock")) tables.put(table, List.of());
        tables.put("ivatipo", List.of(MasterDataTestFixtures.vatType("1")));
        tables.put("almacen", List.of(MasterDataTestFixtures.warehouse("1")));
        tables.put("articuloclase", List.of(MasterDataTestFixtures.category("1", "1")));
        tables.put("articulo", List.of(
                product("0001", crossPrimary ? "0002" : "00999"), product("0002", "00999"),
                product("0003", "00888"), product("0004", "00888"), product("0005", "00777"), product("0006", "00666")));
        Path archive = temporary.resolve("shared.BHB");
        StringBuilder schema = new StringBuilder("<Root><DBVersion>3.30</DBVersion>");
        var entries = new LinkedHashMap<String, String>();
        tables.forEach((table, rows) -> {
            var columns = rows.isEmpty() ? List.of("Name") : rows.getFirst().keySet().stream().sorted(String.CASE_INSENSITIVE_ORDER).toList();
            schema.append("<Table Name=\"").append(table).append("\" CreateSQL=\"CREATE TABLE ").append(table).append(" (")
                    .append(String.join(",", columns.stream().map(column -> column + " varchar(255)").toList())).append(")\"/>");
            var data = new StringBuilder();
            rows.forEach(row -> data.append(String.join(",", columns.stream().map(row::get).toList())).append("\r\n"));
            entries.put(table + ".dat", data.toString());
        });
        entries.put("STRU.XML", schema.append("</Root>").toString());
        try (var output = new org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(archive.toFile())) {
            for (var item : entries.entrySet()) {
                byte[] bytes = item.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                var entry = new org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry();
                entry.setName(item.getKey()); entry.setSize(bytes.length);
                output.putArchiveEntry(entry); output.write(bytes); output.closeArchiveEntry();
            }
        }
        return archive;
    }

    private static Map<String, String> product(String code, String barcode) {
        var product = MasterDataTestFixtures.product(code, barcode, "0", "1");
        product.put("Oferta", "0"); product.put("PrecioOferta", "0.0000");
        return product;
    }
}
