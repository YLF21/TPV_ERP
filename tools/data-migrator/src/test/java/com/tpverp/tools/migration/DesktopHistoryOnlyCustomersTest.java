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
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopHistoryOnlyCustomersTest {
    @TempDir Path directory;
    final JsonMapper json = JsonMapper.builder().build();

    ObjectNode plan(DesktopMigrationSession session, String selected) {
        var result = json.createObjectNode();
        result.put("version", 1).put("sourceSha256", session.sourceSha256()); result.putArray("rules");
        if (selected != null) result.set("historyOnlyCustomers", json.readTree(selected));
        return result;
    }

    Map<String,String> customer() {
        var result = new LinkedHashMap<>(MasterDataTestFixtures.customer("001"));
        result.put("CIF", "ERRATA ORIGINAL"); result.put("NombreES", "Nombre original");
        return result;
    }

    Map<String,List<Map<String,String>>> tables() {
        var tables = new LinkedHashMap<String,List<Map<String,String>>>();
        tables.put("cliente", List.of(customer()));
        tables.put("factura", List.of(HistoricalDocumentTestFixtures.document("F1", "2026-08-20", "1", "12.3400", "0")));
        return tables;
    }

    Path archive(Map<String,List<Map<String,String>>> tables) throws Exception {
        var fixture = new DesktopPartyOmissionsTest(); fixture.directory = directory;
        return fixture.archive(tables);
    }

    @Test void onlyHistoricalMasterIsOmittedAndTypoAndLegacyStillRejectFiscalDocument() throws Exception {
        Path source = archive(tables()); byte[] before = Files.readAllBytes(source);
        try (var session = new DesktopMigrationSession(json)) {
            session.open(source);
            var selected = plan(session, "[1]");
            var omitted = DesktopPartyOmissions.inspect(session, selected);
            assertThat(omitted.excludesRow("cliente:1")).isTrue();
            assertThat(omitted.historyOnlyCustomer("0001")).isTrue();
            assertThat(omitted.counts()).containsEntry("customers", 1L);
            assertThat(omitted.audit()).containsEntry("historyOnlyCustomers", 1L);
            assertThat(DesktopPartyOmissionReceipt.read(json.valueToTree(omitted.audit()))).isEqualTo(omitted.audit());
            assertThat(session.resolutions(selected).parties()).isEmpty();
            var seen = new ArrayList<String>();
            session.forEachTable("cliente", selected, row -> seen.add(row.source().get("CIF")));
            assertThat(seen).containsExactly("ERRATA ORIGINAL");
            session.forEachTable("factura", selected, row -> assertThat(row.source().get("Total")).isEqualTo("12.3400"));
            var simulation = json.valueToTree(session.simulate(selected, null));
            assertThat(simulation.path("accepted").asBoolean()).as(simulation.toString()).isTrue();
            assertThat(simulation.path("sourceOnlyParties")).isEqualTo(json.valueToTree(omitted.audit()));
            var original = plan(session, null);
            assertThat(session.planSha256(selected)).isNotEqualTo(session.planSha256(original));
            var typo = original.deepCopy(); typo.putArray("sourceOnlyTypoCustomers").add(1);
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, typo)).hasMessage("PLAN_SOURCE_ONLY_TYPO_CUSTOMER_DOCUMENT_LINK");
            var legacy = original.deepCopy(); legacy.putObject("sourceOnlyParties").putArray("cliente").add(1);
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, legacy)).hasMessage("PLAN_SOURCE_ONLY_PARTY_DOCUMENT_PRESENT");
            assertThat(DesktopPartyOmissions.inspect(session, original).excludesRow("cliente:1")).isFalse();
        }
        assertThat(Files.readAllBytes(source)).isEqualTo(before);
    }

    @Test void strictOrdinalsSourceBindingAndConflictsAreValidatedBeforeReading() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(tables()));
            for (String raw : List.of("null", "{}", "[0]", "[-1]", "[1.0]", "[\"1\"]", "[1,1]", "[9007199254740992]"))
                assertThatThrownBy(() -> session.planSha256(plan(session, raw))).as(raw).isInstanceOf(IllegalArgumentException.class);
            for (String property : List.of("sourceOnlyTypoCustomers", "sourceOnlyParties", "partyReviews")) {
                var overlap = plan(session, "[1]");
                if ("sourceOnlyTypoCustomers".equals(property)) overlap.putArray(property).add(1);
                if ("sourceOnlyParties".equals(property)) overlap.putObject(property).putArray("cliente").add(1);
                if ("partyReviews".equals(property)) overlap.set(property, json.readTree("""
                        [{"primary":"cliente:1","members":["cliente:1"],"legalName":"Real name","documentType":"OTRO","documentNumber":"REAL"}]
                        """));
                assertThatThrownBy(() -> session.planSha256(overlap)).as(property).hasMessage("PLAN_SOURCE_ONLY_PARTY_SELECTION_CONFLICT");
            }
            var wrong = plan(session, "[1]"); wrong.put("sourceSha256", "0".repeat(64));
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, wrong)).hasMessage("PLAN_SOURCE_MISMATCH");
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "[2]"))).hasMessage("PLAN_SOURCE_ONLY_PARTY_ROW_MISSING");
        }
        var duplicate = tables(); duplicate.put("cliente", List.of(customer(), customer()));
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(duplicate));
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "[1]")))
                    .hasMessage("PLAN_SOURCE_ONLY_PARTY_IDENTITY_AMBIGUOUS");
        }
    }

    @Test void requiresAnActualImportableCustomerDocumentAndRejectsIncompleteEvidence() throws Exception {
        for (String table : List.of("none", "ticketcolgando", "albaranproveedor")) {
            var data = new LinkedHashMap<String,List<Map<String,String>>>(); data.put("cliente", List.of(customer()));
            if (!"none".equals(table)) data.put(table, List.of(HistoricalDocumentTestFixtures.document("F1", "2026-08-20", "1", "12.34", "0")));
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(data));
                assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "[1]")))
                        .as(table).hasMessage("PLAN_HISTORY_ONLY_CUSTOMER_DOCUMENT_REQUIRED");
            }
        }
        for (String field : List.of("Fecha", "Total", "DocumentoNo")) {
            var data = tables(); var doc = new LinkedHashMap<>(data.get("factura").getFirst());
            doc.put(field, "Fecha".equals(field) || "DocumentoNo".equals(field) ? "" : "bad"); data.put("factura", List.of(doc));
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(data));
                assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "[1]")))
                        .as(field).hasMessage("PLAN_HISTORY_ONLY_CUSTOMER_UNVERIFIABLE");
            }
        }
        var unknown = tables(); unknown.put("membresia", List.of(Map.of("UnknownOwner", "1")));
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(unknown));
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "[1]")))
                    .hasMessage("PLAN_HISTORY_ONLY_CUSTOMER_UNVERIFIABLE");
        }
    }

    @Test void historicalDocumentCannotOverrideEconomicLinksEvenInExcludedTablesOrSourceMaster() throws Exception {
        for (String table : List.of("ticketsincobrado", "otrosincobrado", "clientediariototal", "punto", "puntoentrada",
                "puntosalida", "vale", "cupon", "clienteextra")) {
            var data = tables(); data.put(table, List.of(Map.of("EmpresaID", "0001", "Saldo", "5", "Total", "5")));
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(data));
                assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "[1]")))
                        .as(table).hasMessage("PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK");
            }
        }
        for (String field : List.of("Saldo", "Deuda", "SerSocio", "MaxSobregiro", "TarjetaSocioID")) {
            var data = tables(); var master = customer(); master.put(field, "5"); data.put("cliente", List.of(master));
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(data));
                assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "[1]")))
                        .as(field).hasMessage("PLAN_HISTORY_ONLY_CUSTOMER_ECONOMIC_LINK");
            }
        }
    }

    @Test void receiptExtensionRemainsStrictAndBackwardCompatible() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(tables()));
            ObjectNode receipt = json.valueToTree(DesktopPartyOmissions.inspect(session, plan(session, "[1]")).audit());
            for (String value : List.of("null", "0", "-1", "2", "1.0", "\"1\"")) {
                var invalid = receipt.deepCopy(); invalid.set("historyOnlyCustomers", json.readTree(value));
                assertThatThrownBy(() -> DesktopPartyOmissionReceipt.read(invalid)).hasMessage("PARTY_OMISSION_RECEIPT_INVALID");
            }
            receipt.remove("historyOnlyCustomers");
            assertThat(DesktopPartyOmissionReceipt.read(receipt)).doesNotContainKey("historyOnlyCustomers");
        }
    }
}
