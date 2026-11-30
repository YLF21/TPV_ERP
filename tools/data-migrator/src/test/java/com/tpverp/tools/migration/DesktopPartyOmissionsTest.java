package com.tpverp.tools.migration;

import static org.assertj.core.api.Assertions.*;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopPartyOmissionsTest {
    @TempDir Path directory;
    final JsonMapper json = JsonMapper.builder().build();

    ObjectNode plan(DesktopMigrationSession session, String selection) {
        var plan = json.createObjectNode(); plan.put("version", 1); plan.put("sourceSha256", session.sourceSha256());
        plan.putArray("rules");
        if (selection != null) plan.set("sourceOnlyParties", json.readTree(selection));
        return plan;
    }
    Path archive(Map<String, List<Map<String, String>>> tables) throws Exception {
        var fixture = new DesktopSourceOnlyTablesTest(); fixture.directory = directory;
        var data = new LinkedHashMap<>(tables);
        DesktopSourceOnlyTables.ALLOWED.forEach(table -> data.put(table, List.of()));
        return fixture.archive(data);
    }
    Map<String,String> party(String id) {
        var row = new LinkedHashMap<>(MasterDataTestFixtures.customer(id)); row.put("PersonaContacto", "Contact"); return row;
    }

    @Test void explicitOmissionsRemoveOnlyFiscalRequirementsAndKeepAllSourceRows() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(party("1")), "proveedor", List.of(party("2")),
                    "articulo", List.of(MasterDataTestFixtures.product("P1", "", "2", "1")))));
            var original = plan(session, null);
            var before = json.valueToTree(session.simulate(original, null));
            var selected = plan(session, "{\"cliente\":[1],\"proveedor\":[1]}");
            var omissions = DesktopPartyOmissions.inspect(session, selected);
            assertThat(omissions.counts()).containsEntry("customers", 1L).containsEntry("suppliers", 1L)
                    .containsEntry("supplierContacts", 1L).containsEntry("productSupplierLinks", 1L);
            assertThat(omissions.excludes("proveedor", "002")).isTrue();
            assertThat(omissions.excludes("cliente", "2")).isFalse();
            var after = json.valueToTree(session.simulate(selected, null));
            assertThat(after.path("issues").toString()).doesNotContain("FISCAL_DOCUMENT_")
                    .contains("PRODUCT_TAX_INCLUDED_REQUIRED");
            assertThat(after.path("accepted").asBoolean()).isFalse();
            assertThat(after.path("sourceOnlyParties")).isEqualTo(json.valueToTree(omissions.audit()));
            assertThat(after.at("/sourceOnlyParties/evidenceSha256").asText()).matches("[0-9A-Fa-f]{64}");
            assertThat(after.path("simulationSha256")).isNotEqualTo(before.path("simulationSha256"));
            assertThat(session.resolutions(selected).parties()).isEmpty();
            assertThat(session.validatedResolution(json.valueToTree(session.resolutions(selected)), selected).parties()).isEmpty();
            assertThatThrownBy(() -> session.validatedResolution(json.valueToTree(session.resolutions()), selected))
                    .hasMessage("RESOLUTION_PARTY_SET_MISMATCH");
            var seen = new ArrayList<String>(); session.forEachTable("cliente", selected, row -> seen.add(row.sourceRowId()));
            assertThat(seen).containsExactly("cliente:1");
            var preview = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "cliente", "plan", selected))));
            assertThat(preview.path("total").asLong()).isOne();
            assertThat(json.valueToTree(session.simulate(original, null)).path("simulationSha256")).isEqualTo(before.path("simulationSha256"));
        }
    }

    @Test void selectionsRejectNonNumericOrdinalsDuplicatesMissingRowsAndForeignCopies() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(party("1")))));
            for (String raw : List.of("null", "[]", "{\"other\":[]}", "{\"cliente\":[\"1\"]}",
                    "{\"cliente\":[0]}", "{\"cliente\":[-1]}", "{\"cliente\":[1.0]}", "{\"cliente\":[1,1]}", "{\"cliente\":[2]}")) {
                assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, raw))).isInstanceOf(IllegalArgumentException.class);
            }
            var wrong = plan(session, "{\"cliente\":[1]}"); wrong.put("sourceSha256", "0".repeat(64));
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, wrong)).hasMessage("PLAN_SOURCE_MISMATCH");
            var empty = json.valueToTree(session.simulate(plan(session, "{\"cliente\":[],\"proveedor\":[]}"), null));
            assertThat(empty.has("sourceOnlyParties")).isFalse();
        }
    }

    @Test void rejectsFiscalIdentitiesAmbiguousRoleKeysAndEveryDirectEconomicLink() throws Exception {
        for (String field : List.of("CIF", "NumeroIVA")) {
            var documented = new LinkedHashMap<>(party("1")); documented.put(field, "B12345678");
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("cliente", List.of(documented))));
                assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "{\"cliente\":[1]}")))
                        .hasMessage("PLAN_SOURCE_ONLY_PARTY_DOCUMENT_PRESENT");
            }
        }
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("cliente", List.of(party("1"), party("001")))));
            assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "{\"cliente\":[1]}")))
                    .hasMessage("PLAN_SOURCE_ONLY_PARTY_IDENTITY_AMBIGUOUS");
        }
        for (String table : List.of("punto", "vale", "ticketsincobrado", "otrosincobrado", "clientediariototal")) {
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("cliente", List.of(party("1")), table, List.of(Map.of("EmpresaID", "1", "Total", "5")))));
                assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "{\"cliente\":[1]}")))
                        .hasMessage("PLAN_SOURCE_ONLY_PARTY_ECONOMIC_LINK");
            }
        }
        for (String table : List.of("otrosinpagado", "proveedordiariototal")) {
            try (var session = new DesktopMigrationSession(json)) {
                session.open(archive(Map.of("proveedor", List.of(party("1")), table, List.of(Map.of("EmpresaID", "1", "Total", "5")))));
                assertThatThrownBy(() -> DesktopPartyOmissions.inspect(session, plan(session, "{\"proveedor\":[1]}")))
                        .hasMessage("PLAN_SOURCE_ONLY_PARTY_ECONOMIC_LINK");
            }
        }
    }

    @Test void fiscalRulesDoNotHideNonFiscalMappingErrorsAndVoucherRoleIsNotGuessed() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive(Map.of("proveedor", List.of(party("1")), "vale", List.of(Map.of("EmpresaID", "1")))));
            var selected = plan(session, "{\"proveedor\":[1]}");
            assertThatCode(() -> DesktopPartyOmissions.inspect(session, selected)).doesNotThrowAnyException();
            selected.set("rules", json.readTree("""
                    [{"id":"fiscal","table":"proveedor","type":"FIELD_MAPPING","sourceField":"CIF","targetField":"targetDocumentType","mapping":{}},
                     {"id":"contact","table":"proveedor","type":"FIELD_MAPPING","sourceField":"CIF","targetField":"targetContactPhone","constantValue":"555"}]
                    """));
            // Source-only rows still run non-fiscal transformations and all their safety checks.
            var row = new DesktopMigrationTransform().apply("proveedor", "proveedor:1", Map.of("CIF", ""), selected, true);
            assertThat(row.issues()).extracting(DesktopMigrationTransform.Issue::code).containsExactly("MAPPING_CONTACT_NAME_REQUIRED");
        }
    }
}
