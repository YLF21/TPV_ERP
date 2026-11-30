package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopTypoCustomerOmissionsTest {
    @TempDir Path directory;
    final JsonMapper json = JsonMapper.builder().build();

    ObjectNode plan(DesktopMigrationSession session, String selection) {
        ObjectNode result = json.createObjectNode();
        result.put("version", 1).put("sourceSha256", session.sourceSha256()); result.putArray("rules");
        if (selection != null) result.set("sourceOnlyTypoCustomers", json.readTree(selection));
        return result;
    }
    Path archive(Map<String, List<Map<String, String>>> tables) throws Exception {
        var fixture = new DesktopPartyOmissionsTest(); fixture.directory = directory;
        return fixture.archive(tables);
    }
    Map<String, String> customer(String id, String document) {
        var row = new LinkedHashMap<>(MasterDataTestFixtures.customer(id)); row.put("CIF", document); return row;
    }
    JsonNode queue(DesktopMigrationSession session, JsonNode plan) {
        return json.valueToTree(session.dispatch("PARTY_REVIEW", json.valueToTree(Map.of("plan", plan))));
    }

    Path schemaOnlyTable(String table, List<String> columns) throws Exception {
        Path base = archive(Map.of("cliente", List.of(customer("1", "ERRATA"))));
        Path result = directory.resolve("schema-only.BHB");
        try (var input = org.apache.commons.compress.archivers.sevenz.SevenZFile.builder().setPath(base).get();
                var output = new org.apache.commons.compress.archivers.sevenz.SevenZOutputFile(result.toFile())) {
            org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry entry;
            while ((entry = input.getNextEntry()) != null) {
                var buffer = new java.io.ByteArrayOutputStream(); byte[] block = new byte[8192]; int count;
                while ((count = input.read(block)) >= 0) buffer.write(block, 0, count);
                byte[] data = buffer.toByteArray();
                if (entry.getName().equals("STRU.XML")) {
                    String ddl = "<Table Name=\"" + table + "\" CreateSQL=\"CREATE TABLE " + table + " ("
                            + String.join(",", columns.stream().map(column -> column + " varchar(255)").toList()) + ")\"/>";
                    data = new String(data, java.nio.charset.StandardCharsets.UTF_8).replace("</Root>", ddl + "</Root>")
                            .getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }
                var copied = new org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry();
                copied.setName(entry.getName()); copied.setSize(data.length);
                output.putArchiveEntry(copied); output.write(data); output.closeArchiveEntry();
            }
        }
        return result;
    }

    @Test void schemaOnlySessionParameterIsNotOwnerButMissingBusinessEvidenceStillFailsClosed() throws Exception {
        List<String> parameters = List.of("DeviceUUID", "EmpleadoNombre", "EmpresaIDPorDescuento", "LoginTiempo",
                "MySQLID", "MysqlIDUser", "Observacion", "OrdenadorNombre", "ProgramaID");
        try (var session = new DesktopMigrationSession(json)) {
            session.open(schemaOnlyTable("ordenadorejecutando", parameters));
            assertThat(queue(session, plan(session, "[1]")).path("total").asInt()).isZero();
        }
        for (String field : List.of("ClienteID", "EmpresaID", "Saldo", "UnknownValue")) {
            var changed = new ArrayList<>(parameters); changed.add(field);
            try (var session = new DesktopMigrationSession(json)) {
                session.open(schemaOnlyTable("ordenadorejecutando", changed));
                assertThatThrownBy(() -> queue(session, plan(session, "[1]")))
                        .as(field).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE");
            }
        }
        for (String table : List.of("ticketcolgando", "clienteextra")) {
            try (var session = new DesktopMigrationSession(json)) {
                session.open(schemaOnlyTable(table, List.of("EmpresaID", "Saldo")));
                assertThatThrownBy(() -> queue(session, plan(session, "[1]")))
                        .as(table).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE");
            }
        }
    }

    @Test void explicitTypoCanRetainOriginalFiscalDataWithoutDeletingSourceOrChangingLegacyRule() throws Exception {
        Path source = archive(Map.of("cliente", List.of(customer("1", "ERRATA"))));
        byte[] before = Files.readAllBytes(source);
        try (var session = new DesktopMigrationSession(json)) {
            session.open(source);
            var original = plan(session, null);
            var legacy = original.deepCopy(); legacy.putObject("sourceOnlyParties").putArray("cliente").add(1);
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, legacy)).hasMessage("PLAN_SOURCE_ONLY_PARTY_DOCUMENT_PRESENT");
            var selected = plan(session, "[1]");
            assertThat(queue(session, selected).path("total").asInt()).isZero();
            var omissions = DesktopPartyOmissions.inspect(session, selected);
            assertThat(omissions.excludesRow("cliente:1")).isTrue();
            assertThat(omissions.counts()).containsEntry("customers", 1L);
            var seen = new ArrayList<String>(); session.forEachTable("cliente", selected, row -> seen.add(row.source().get("CIF")));
            assertThat(seen).containsExactly("ERRATA");
            assertThat(session.resolutions(selected).parties()).isEmpty();
            assertThat(session.validatedResolution(json.valueToTree(session.resolutions(selected)), selected).parties()).isEmpty();
            ObjectNode stale = json.valueToTree(session.resolutions(original)); stale.putArray("parties").addObject().put("kind", "CUSTOMER")
                    .put("token", "stale-party").put("sourceId", "1").put("resolvedDocumentType", "OTRO").put("resolvedDocumentNumber", "ERRATA");
            stale.putArray("productIdentifiers"); stale.putArray("vouchers");
            assertThatThrownBy(() -> session.validatedResolution(stale, selected))
                    .hasMessage("RESOLUTION_PARTY_SET_MISMATCH");
            var simulation = json.valueToTree(session.simulate(selected, null));
            assertThat(simulation.path("accepted").asBoolean()).as(simulation.toString()).isTrue();
            assertThat(simulation.path("sourceOnlyParties")).isEqualTo(json.valueToTree(omissions.audit()));
            assertThat(session.planSha256(selected)).isNotEqualTo(session.planSha256(original));
            assertThat(queue(session, original).path("total").asInt()).isOne();
        }
        assertThat(Files.readAllBytes(source)).isEqualTo(before);
    }

    @Test void strictShapeAndDisjointSelectionsAreCheckedBeforeReading() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")))));
            for (String raw : List.of("null", "{}", "[0]", "[-1]", "[1.0]", "[\"1\"]", "[1,1]", "[9007199254740992]"))
                assertThatThrownBy(() -> session.planSha256(plan(session, raw))).isInstanceOf(IllegalArgumentException.class);
            var missing = plan(session, "[2]");
            assertThatThrownBy(() -> queue(session, missing)).hasMessage("PLAN_SOURCE_ONLY_PARTY_ROW_MISSING");
            var overlap = plan(session, "[1]"); overlap.putObject("sourceOnlyParties").putArray("cliente").add(1);
            assertThatThrownBy(() -> session.planSha256(overlap)).hasMessage("PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT");
            var reviewed = plan(session, "[1]"); reviewed.set("partyReviews", json.readTree("""
                    [{"primary":"cliente:1","members":["cliente:1"],"legalName":"Correct","documentType":"OTRO","documentNumber":"A"}]
                    """));
            assertThatThrownBy(() -> session.planSha256(reviewed)).hasMessage("PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT");
            var wrong = plan(session, "[1]"); wrong.put("sourceSha256", "0".repeat(64));
            assertThatThrownBy(() -> queue(session, wrong)).hasMessage("PLAN_SOURCE_MISMATCH");
        }
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA"), customer("001", "OTHER")))));
            assertThatThrownBy(() -> queue(session, plan(session, "[1]"))).hasMessage("PLAN_SOURCE_ONLY_PARTY_IDENTITY_AMBIGUOUS");
        }
    }

    @Test void everySourceDocumentIncludingExcludedCancelledAndAlternativeOwnerColumnsBlocks() throws Exception {
        for (String table : List.of("ticket", "factura", "extra", "albaran", "ticketextra", "ticketcolgando", "abono", "devolucion", "pedidocliente")) {
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")), table,
                        List.of(Map.of("EmpresaID", "99", "ClienteID", "001", "Anulado", "1", "Total", "0")))));
                assertThatThrownBy(() -> queue(session, plan(session, "[1]")))
                        .as(table).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_DOCUMENT_LINK");
            }
        }
        for (String field : List.of("EmpresaID", "ClienteID", "EmpresaIDFactura", "FacturarClienteID", "CustomerID", "ID_Cliente")) {
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")), "factura", List.of(Map.of(field, "1")))));
                assertThatThrownBy(() -> queue(session, plan(session, "[1]")))
                        .as(field).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_DOCUMENT_LINK");
            }
        }
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")), "facturaproveedor", List.of(Map.of("EmpresaID", "1")))));
            assertThatCode(() -> queue(session, plan(session, "[1]"))).doesNotThrowAnyException();
        }
    }

    @Test void sourceEconomicFieldsAndMembershipCannotBeErasedByMappings() throws Exception {
        for (String field : List.of("Saldo", "SaldoPuntos", "Deuda", "MaxSobregiro", "SerSocio", "TarjetaSocioID", "LoyaltyBalance", "ImporteAcumulado", "Descuento")) {
            var row = new LinkedHashMap<>(customer("1", "ERRATA")); row.put(field, "5");
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("cliente", List.of(row))));
                var selected = plan(session, "[1]");
                selected.set("rules", json.readTree("""
                        [{"id":"hide","table":"cliente","type":"FIELD_MAPPING","constantValue":"CORRECTED","targetField":"targetDocumentNumber"}]
                        """));
                assertThatThrownBy(() -> queue(session, selected)).as(field).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK");
            }
        }
        for (String table : List.of("punto", "puntoentrada", "puntosalida", "vale", "cupon", "ticketsincobrado", "otrosincobrado", "clientediariototal", "clienteextra")) {
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")), table,
                        List.of(Map.of("EmpresaID", "1", "ClienteID", "2", "Saldo", "clienteextra".equals(table) ? "1" : "0", "Total", "0")))));
                assertThatThrownBy(() -> queue(session, plan(session, "[1]")))
                        .as(table).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK");
            }
        }
    }

    @Test void customerExtraAdministrativeOneToOneRowsAreNotEconomicEvidence() throws Exception {
        var extension = new LinkedHashMap<String, String>();
        extension.put("EmpresaID", "1"); extension.put("TiempoUltimoUsar", "2026-01-01");
        extension.put("ConsultaParcial", "1"); extension.put("Signo", "1"); extension.put("TiempoSigno", "2026-01-01");
        extension.put("UpdateTimeStamp", "2026-01-01"); extension.put("CreateTimeStamp", "2025-01-01");
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")), "clienteextra", List.of(extension))));
            assertThat(queue(session, plan(session, "[1]")).path("total").asInt()).isZero();
        }
        for (String field : List.of("Saldo", "Puntos", "SerSocio", "UnknownValue")) {
            var valued = new LinkedHashMap<>(extension); valued.put(field, "5");
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")), "clienteextra", List.of(valued))));
                assertThatThrownBy(() -> queue(session, plan(session, "[1]")))
                        .as(field).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK");
            }
        }
    }

    @Test void changingLoyaltyDestinationDoesNotHideOriginalCustomerAndMalformedBalancesBlock() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")), "punto",
                    List.of(Map.of("ClienteID", "1", "AlternateID", "2", "Saldo", "10")))));
            var selected = plan(session, "[1]");
            selected.set("rules", json.readTree("""
                    [{"id":"points","table":"punto","type":"POINTS_TO_LOYALTY","pointsField":"Saldo","customerField":"AlternateID",
                    "pointsPerUnit":"10","eurosPerUnit":"1","destination":"LOYALTY","rounding":"HALF_UP"}]
                    """));
            assertThatThrownBy(() -> queue(session, selected)).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK");
        }
        var row = new LinkedHashMap<>(customer("1", "ERRATA")); row.put("Saldo", "invalid");
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(row))));
            assertThatThrownBy(() -> queue(session, plan(session, "[1]"))).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_ECONOMIC_LINK");
        }
    }

    @Test void unverifiableHeaderUnknownEconomicTableOrChangedSourceFailsClosed() throws Exception {
        for (String table : List.of("factura", "ticketcolgando", "membresia")) {
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")), table, List.of(Map.of("UnknownOwner", "1")))));
                assertThatThrownBy(() -> queue(session, plan(session, "[1]")))
                        .as(table).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE");
            }
        }
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(customer("1", "ERRATA")))));
            var selected = plan(session, "[1]");
            archive(Map.of("cliente", List.of(customer("1", "CHANGED"))));
            assertThatThrownBy(() -> queue(session, selected)).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_UNVERIFIABLE");
        }
    }

    @Test void originalCaseNumbersAndKeysSurviveOmissionsAndUndoWithLegacyBaseline() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(customer("1", ""), customer("2", "TYPO2"), customer("3", "TYPO3")))));
            var base = plan(session, null); base.putObject("sourceOnlyParties").putArray("cliente").add(1);
            var before = queue(session, base);
            assertThat(before.at("/cases/0/id").asText()).isEqualTo("F-01");
            assertThat(before.at("/cases/1/id").asText()).isEqualTo("F-02");
            var selected = base.deepCopy(); selected.putArray("sourceOnlyTypoCustomers").add(2);
            var after = queue(session, selected);
            assertThat(after.at("/cases/0/id").asText()).isEqualTo("F-02");
            assertThat(after.at("/cases/0/caseKey")).isEqualTo(before.at("/cases/1/caseKey"));
            assertThat(queue(session, base)).isEqualTo(before);
            selected.withArray("sourceOnlyTypoCustomers").add(3);
            assertThat(queue(session, selected).path("total").asInt()).isZero();
        }
    }
}
