package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopSharedVoucherTest {
    @TempDir Path temporary;
    final JsonMapper json = JsonMapper.builder().build();

    @Test void previewSimulationAndResolutionInventoryPreserveAllMembersWithoutOwners() throws Exception {
        try (var session = new DesktopMigrationSession()) {
            var original = List.of(voucher("00001", "shared", "0", "0", ""),
                    voucher("aBc-02", "shared", "1", "0", ""), voucher("00003", "unique", "0", "-1", "2020-02-29"));
            Path source = archive(temporary.resolve("valid.BHB"), original);
            byte[] before = java.nio.file.Files.readAllBytes(source);
            session.open(source);
            var plan = plan(session);
            var inventory = json.valueToTree(session.resolutions());
            assertThat(inventory.path("vouchers").size()).isZero();
            assertThat(session.validatedResolution(inventory).vouchers()).isEmpty();
            for (JsonNode resolution : new JsonNode[] {null, inventory}) {
                var simulation = json.valueToTree(session.simulate(plan, resolution));
                assertThat(simulation.path("accepted").asBoolean()).isTrue();
                assertThat(simulation.path("pendingResolutions").asLong()).isZero();
                assertThat(simulation.path("issues").toString()).doesNotContain("SHARED_VOUCHER_LOCALIZER_DOCUMENT_NUMBER").doesNotContain("TECHNICIAN_RESOLUTIONS_REQUIRED");
            }
            var rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "vale", "plan", plan))));
            assertThat(rows.at("/rows/0/result/targetVoucherCode").asText()).isEqualTo("00001");
            assertThat(rows.at("/rows/1/result/targetVoucherCode").asText()).isEqualTo("aBc-02");
            assertThat(rows.at("/rows/2/result/targetVoucherCode").asText()).isEqualTo("00003");
            assertThat(rows.at("/rows/1/result/targetVoucherBalance").asText()).isEqualTo("0.00");
            assertThat(rows.at("/rows/1/result/targetVoucherStatus").asText()).isEqualTo("CONSUMED");
            assertThat(rows.at("/rows/2/result/targetVoucherBalance").asText()).isEqualTo("8.25");
            assertThat(rows.at("/rows/2/result/targetVoucherExpiresOn").asText()).isEqualTo("2020-02-29");
            assertThat(rows.at("/rows/0/result/targetVoucherExpiresOn").isNull()).isTrue();
            for (int i = 0; i < original.size(); i++) assertThat(json.convertValue(rows.path("rows").get(i).path("source"), Map.class)).isEqualTo(original.get(i));
            assertThat(java.nio.file.Files.readAllBytes(source)).isEqualTo(before);
        }
    }

    @Test void oldOwnerOrReplacementPlansAreExplicitlyRejectedWithoutChangingThem() throws Exception {
        try (var session = new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("old.BHB"), List.of(voucher("1", "S", "0", "0", ""), voucher("2", "S", "0", "0", ""))));
            for (boolean owner : new boolean[] {true, false}) {
                var inventory = json.valueToTree(session.resolutions());
                ((ObjectNode) inventory).putArray("vouchers").addObject().putNull("retainedSourceId").putArray("candidates").addObject().putNull("replacementLocalizer");
                if (owner) ((ObjectNode) inventory.path("vouchers").get(0)).put("retainedSourceId", "1");
                else ((ObjectNode) inventory.at("/vouchers/0/candidates/0")).put("replacementLocalizer", "OTHER");
                String before = inventory.toString();
                assertThatThrownBy(() -> session.validatedResolution(inventory)).hasMessage("RESOLUTION_VOUCHER_POLICY_INCOMPATIBLE");
                var simulation = json.valueToTree(session.simulate(plan(session), inventory));
                assertThat(simulation.path("accepted").asBoolean()).isFalse();
                assertThat(simulation.path("issues").toString()).contains("RESOLUTION_VOUCHER_POLICY_INCOMPATIBLE");
                assertThat(inventory.toString()).isEqualTo(before);
            }
        }
    }

    @Test void invalidIdentityAndEconomicStateBlockWithRowEvidenceBeforeWriting() throws Exception {
        var scenarios = new LinkedHashMap<String,List<Map<String,String>>>();
        scenarios.put("VOUCHER_DOCUMENT_NUMBER_DUPLICATE", List.of(voucher("01", "S", "0", "0", ""), voucher("01", "S", "0", "0", "")));
        scenarios.put("VOUCHER_DOCUMENT_NUMBER_INVALID", List.of(voucher("", "S", "0", "0", "")));
        scenarios.put("VOUCHER_STATE_INVALID", List.of(voucher("01", "S", "2", "0", "")));
        scenarios.put("VOUCHER_EXPIRED_DATE_REQUIRED", List.of(voucher("01", "S", "0", "1", "")));
        scenarios.put("VOUCHER_EXPIRED_DATE_INVALID", List.of(voucher("01", "S", "0", "1", "2023-02-29")));
        var amount = new LinkedHashMap<>(voucher("01", "S", "0", "0", "")); amount.put("Importe", "8.251");
        scenarios.put("VOUCHER_AMOUNT_INVALID", List.of(amount));
        for (var scenario : scenarios.entrySet()) try (var session = new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve(scenario.getKey()+".BHB"), scenario.getValue()));
            var simulation = json.valueToTree(session.simulate(plan(session), null));
            assertThat(simulation.path("accepted").asBoolean()).as(scenario.getKey()).isFalse();
            JsonNode issue = java.util.stream.StreamSupport.stream(simulation.path("issues").spliterator(), false)
                    .filter(row -> row.path("code").asText().equals(scenario.getKey())).findFirst().orElseThrow();
            assertThat(issue.path("locationPrecision").asText()).isEqualTo("ROW");
            assertThat(issue.path("locations").get(0).path("sourceRowId").asText()).isEqualTo("vale:1");
            Connection connection = mock(Connection.class);
            assertThatThrownBy(() -> DesktopVoucherProjection.verifyTarget(connection, UUID.randomUUID(), session, plan(session)))
                    .hasMessage("IMPORT_PREVIEW_HAS_ERRORS");
            verifyNoInteractions(connection);
        }
    }

    @Test void caseInsensitiveCollisionsWhitespaceAndOversizedDocumentNumbersAreNeverRewritten() {
        var source = List.of(voucher("abc", "S", "0", "0", ""), voucher("ABC", "T", "0", "0", ""));
        var previews = new ArrayList<DesktopMigrationTransform.Preview>();
        for (int i=0; i<source.size(); i++) previews.add(new DesktopMigrationTransform().apply("vale", "vale:"+(i+1), source.get(i), null));
        var projection = DesktopVoucherProjection.inspect(consumer -> previews.forEach(consumer));
        assertThat(projection.apply(previews.getFirst()).issues()).anyMatch(issue -> issue.code().equals("VOUCHER_DOCUMENT_NUMBER_DUPLICATE"));
        for (String value : List.of(" 001", "001 ", "00 1", "X".repeat(33), "a\nb")) assertThat(DesktopVoucherProjection.validCode(value)).isFalse();
        assertThat(DesktopVoucherProjection.validCode("aBc-001")).isTrue();
    }

    @Test void blankRepeatedLongAndOtherDocumentsLocalizersAreOnlySourceInformation() throws Exception {
        try (var session = new DesktopMigrationSession()) {
            var originals = List.of(voucher("00001", "", "0", "0", ""), voucher("AbC002", "00001", "0", "0", ""),
                    voucher("00003", "x".repeat(80), "0", "0", ""), voucher("00004", "", "0", "0", ""));
            session.open(archive(temporary.resolve("localizers.BHB"), originals));
            var simulation = json.valueToTree(session.simulate(plan(session), null));
            assertThat(simulation.path("accepted").asBoolean()).isTrue();
            assertThat(simulation.path("pendingResolutions").asLong()).isZero();
            assertThat(session.resolutions().vouchers()).isEmpty();
            var rows = new ArrayList<DesktopMigrationTransform.Preview>();
            session.forEachTable("vale", plan(session), rows::add);
            for (int i=0; i<rows.size(); i++) {
                assertThat(rows.get(i).issues()).isEmpty();
                assertThat(rows.get(i).result().get("targetVoucherCode")).isEqualTo(originals.get(i).get("DocumentoNo"));
                assertThat(rows.get(i).result().get("targetVoucherCodeMode")).isEqualTo("DOCUMENT_NUMBER");
                assertThat(rows.get(i).result().get("targetVoucherOriginalLocalizer")).isEqualTo(originals.get(i).get("Localizador"));
            }
        }
    }

    @Test void targetCheckReadsOnlyCanonicalCodeAndNeverReservesLocalizers() throws Exception {
        try (var session = new DesktopMigrationSession()) {
            session.open(archive(temporary.resolve("target.BHB"), List.of(voucher("aBc001", "UNIQUE", "0", "0", ""))));
            Connection connection = mock(Connection.class); PreparedStatement query = mock(PreparedStatement.class); ResultSet rows = mock(ResultSet.class);
            when(connection.prepareStatement(startsWith("select exists(select 1 from vale where lower(codigo)"))).thenReturn(query);
            when(connection.createArrayOf(eq("text"), any(Object[].class))).thenAnswer(call -> mock(java.sql.Array.class));
            when(query.executeQuery()).thenReturn(rows);
            UUID store = UUID.randomUUID();
            for (boolean global : new boolean[] {true, false}) {
                when(rows.next()).thenReturn(true); when(rows.getBoolean(1)).thenReturn(true);
                assertThatThrownBy(() -> DesktopVoucherProjection.verifyTarget(connection, store, session, plan(session)))
                        .hasMessage("VOUCHER_CODE_ALREADY_EXISTS_IN_TARGET");
            }
            verify(connection, times(2)).createArrayOf(eq("text"), org.mockito.AdditionalMatchers.aryEq(new Object[] {"aBc001"}));
            verify(query, never()).setObject(eq(2), any());
            verify(query, never()).executeUpdate();
        }
    }

    @Test void standaloneWriterRejectsOwnerDecisionsBeforeAnyWrites() throws Exception {
        Connection connection = mock(Connection.class); PreparedStatement query = mock(PreparedStatement.class); ResultSet rows = mock(ResultSet.class);
        when(connection.prepareStatement(anyString())).thenReturn(query); when(query.executeQuery()).thenReturn(rows);
        when(rows.next()).thenReturn(true); when(rows.getString(1)).thenReturn("001"); when(rows.getString(2)).thenReturn("UTC");
        when(rows.getTimestamp(3)).thenReturn(Timestamp.from(Instant.now()));
        var writer = new DesktopMasterImportWriter(connection, UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        clearInvocations(connection, query);
        assertThatThrownBy(() -> writer.write(mock(DesktopMigrationSession.class), json.createObjectNode(),
                json.readTree("{\"vouchers\":[{\"retainedSourceId\":\"001\"}]}")))
                .hasMessage("RESOLUTION_VOUCHER_POLICY_INCOMPATIBLE");
        verifyNoInteractions(connection, query);
    }

    static Map<String,String> voucher(String document, String localizer, String used, String expired, String expiry) {
        return Map.of("DocumentoNo", document, "Localizador", localizer, "Importe", "8.2500", "Usado", used, "Caducado", expired,
                "Fecha", "2020-02-29", "FechaCaducada", expiry, "DocumentoOrigenTipo", "Ticket", "DocumentoOrigenNo", "001");
    }

    static Path archive(Path path, List<Map<String,String>> vouchers) throws Exception {
        var tables = new LinkedHashMap<String,List<Map<String,String>>>();
        for (String table : List.of("cliente", "proveedor", "punto", "stock", "ivatipo", "almacen", "articuloclase", "articulo")) tables.put(table, List.of());
        tables.put("vale", vouchers);
        var schema = new StringBuilder("<Root><DBVersion>3.30</DBVersion>");
        var entries = new LinkedHashMap<String,String>();
        tables.forEach((table, rows) -> {
            var columns = rows.isEmpty() ? List.of("Name") : rows.getFirst().keySet().stream().sorted().toList();
            schema.append("<Table Name=\"").append(table).append("\" CreateSQL=\"CREATE TABLE ").append(table).append(" (")
                    .append(String.join(",", columns.stream().map(column -> column + " varchar(255)").toList())).append(")\"/>");
            var data = new StringBuilder();
            rows.forEach(row -> data.append(String.join(",", columns.stream().map(row::get).toList())).append("\r\n"));
            entries.put(table + ".dat", data.toString());
        });
        entries.put("STRU.XML", schema.append("</Root>").toString());
        try (var output = new org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(path.toFile())) {
            for (var entry : entries.entrySet()) {
                byte[] bytes = entry.getValue().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                var archiveEntry = new org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry();
                archiveEntry.setName(entry.getKey()); archiveEntry.setSize(bytes.length);
                output.putArchiveEntry(archiveEntry); output.write(bytes); output.closeArchiveEntry();
            }
        }
        return path;
    }

    JsonNode plan(DesktopMigrationSession session) {
        return json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(), "rules", List.of()));
    }
}
