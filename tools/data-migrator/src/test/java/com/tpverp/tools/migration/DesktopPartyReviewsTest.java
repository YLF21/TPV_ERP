package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

class DesktopPartyReviewsTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void checksSpanishControlsAndExplicitForeignDocumentsWithoutImposingSpanishFormat() {
        for (String type : List.of("NIF", "CIF")) {
            assertTrue(DesktopPartyReviews.validFiscal("cliente", type, "B-00000000"));
            assertFalse(DesktopPartyReviews.validFiscal("cliente", type, "B00000001"));
        }
        assertTrue(DesktopPartyReviews.validFiscal("cliente", "DNI", "12345678Z"));
        assertFalse(DesktopPartyReviews.validFiscal("cliente", "DNI", "12345678A"));
        assertFalse(DesktopPartyReviews.validFiscal("cliente", "DNI", "B00000000"));
        assertFalse(DesktopPartyReviews.validFiscal("cliente", "CIF", "12345678Z"));
        assertFalse(DesktopPartyReviews.validFiscal("proveedor", "CIF", "X0000000T"));
        assertTrue(DesktopPartyReviews.validFiscal("cliente", "NIF", "12345678Z"));
        assertTrue(DesktopPartyReviews.validFiscal("cliente", "NIE", "X0000000T"));
        assertFalse(DesktopPartyReviews.validFiscal("cliente", "NIE", "X0000000A"));
        assertTrue(DesktopPartyReviews.validFiscal("proveedor", "OTRO", "FR1234/56"));
        assertTrue(DesktopPartyReviews.validFiscal("cliente", "PASAPORTE", "FOREIGN-99"));
        assertFalse(DesktopPartyReviews.validFiscal("proveedor", "DNI", "12345678Z"));
        assertFalse(DesktopPartyReviews.validFiscal("cliente", "PASAPORTE", "\t"));
        assertFalse(DesktopPartyReviews.validFiscal("cliente", "OTRO", ". / -"));
        assertFalse(DesktopPartyReviews.validFiscal("cliente", "PASAPORTE", "###"));
        assertFalse(DesktopPartyReviews.validFiscal("cliente", "PASAPORTE", "ABC\u0001DEF"));
    }

    @Test void groupsOriginalSeparatorsByRoleAndListsDuplicatesBeforeIndividualProblems() throws Exception {
        try (var session = open(Map.of(
                "cliente", List.of(party("C1", "B00000001"), party("C2", "B.000/000-00"), party("C3", "B00000000")),
                "proveedor", List.of(party("S1", "B00000000"), party("S2", "B-00000000"))))) {
            JsonNode cases = json.valueToTree(DesktopPartyReviews.inspect(session, plan(session, List.of())).queue()).path("cases");
            assertEquals(3, cases.size());
            assertEquals("F-01", cases.at("/0/id").asText());
            assertEquals("cliente:2", cases.at("/0/members/0/rowId").asText());
            assertEquals("proveedor", cases.at("/1/role").asText());
            assertEquals("cliente:1", cases.at("/2/members/0/rowId").asText());
        }
    }

    @Test void exposesSharedCustomerCifOnlyForTheSameValidOriginalAndEffectiveCif() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", " b00000000 "), party("C2", "B00000000"))))) {
            JsonNode plan = plan(session, List.of());
            JsonNode reviewCase = json.valueToTree(DesktopPartyReviews.inspect(session, plan).queue()).at("/cases/0");
            assertEquals("B00000000", reviewCase.path("sharedCustomerCif").asText());
            assertNotEquals(reviewCase.at("/members/0/originalLegalName"), reviewCase.at("/members/1/originalLegalName"));

            ObjectNode mapped = (ObjectNode) plan(session, List.of());
            mapped.set("rules", json.valueToTree(List.of(Map.of("id", "fiscal", "type", "FIELD_MAPPING", "table", "cliente",
                    "constantValue", "NIF", "targetField", "targetDocumentType"))));
            assertEquals("B00000000", json.valueToTree(DesktopPartyReviews.inspect(session, mapped).queue())
                    .at("/cases/0/sharedCustomerCif").asText());

            JsonNode reviewed = json.valueToTree(DesktopPartyReviews.inspect(session, plan(session, List.of(
                    decision(List.of("cliente:1", "cliente:2"), "cliente:1", "CIF", "B00000000")))).queue());
            assertEquals("B00000000", reviewed.at("/cases/0/sharedCustomerCif").asText());
        }
    }

    @Test void omitsSharedCustomerCifForChangedInvalidOrNonCifNumbers() throws Exception {
        for (List<String> documents : List.of(
                List.of("B00000000", "B-00000000"),
                List.of("B-00000000", "B-00000000"),
                List.of("B00000001", "B00000001"),
                List.of("00000000", "00000000"),
                List.of("12345678Z", "12345678Z"))) {
            try (var session = open(Map.of("cliente", List.of(party("C1", documents.get(0)), party("C2", documents.get(1)))))) {
                JsonNode reviewCase = json.valueToTree(DesktopPartyReviews.inspect(session, plan(session, List.of())).queue()).at("/cases/0");
                assertFalse(reviewCase.has("sharedCustomerCif"), documents.toString());
            }
        }
        try (var session = open(Map.of("cliente", List.of(party("C1", "B00000000"), party("C2", "B00000000"))))) {
            ObjectNode mapped = (ObjectNode) plan(session, List.of());
            mapped.set("rules", json.valueToTree(List.of(Map.of("id", "number", "type", "FIELD_MAPPING", "table", "cliente",
                    "constantValue", "A00000000", "targetField", "targetDocumentNumber"))));
            assertFalse(json.valueToTree(DesktopPartyReviews.inspect(session, mapped).queue()).at("/cases/0").has("sharedCustomerCif"));
        }
    }

    @Test void omitsSharedCustomerCifForIncompatibleEffectiveTypesSuppliersAndSingleRows() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "B00000000"), party("C2", "B00000000")),
                "proveedor", List.of(party("S1", "B00000000"), party("S2", "B00000000"))))) {
            JsonNode cases = json.valueToTree(DesktopPartyReviews.inspect(session, plan(session, List.of())).queue()).path("cases");
            assertEquals("B00000000", cases.get(0).path("sharedCustomerCif").asText());
            assertFalse(cases.get(1).has("sharedCustomerCif"));
            for (String type : List.of("DNI", "NIE", "PASAPORTE", "OTRO")) {
                ObjectNode mapped = (ObjectNode) plan(session, List.of());
                mapped.set("rules", json.valueToTree(List.of(Map.of("id", "fiscal", "type", "FIELD_MAPPING", "table", "cliente",
                        "constantValue", type, "targetField", "targetDocumentType"))));
                assertFalse(json.valueToTree(DesktopPartyReviews.inspect(session, mapped).queue())
                        .at("/cases/0").has("sharedCustomerCif"), type);
            }
        }
        try (var session = open(Map.of("cliente", List.of(party("C1", "B00000000"))))) {
            ObjectNode mapped = (ObjectNode) plan(session, List.of());
            mapped.set("rules", json.valueToTree(List.of(Map.of("id", "fiscal", "type", "FIELD_MAPPING", "table", "cliente",
                    "constantValue", "DNI", "targetField", "targetDocumentType"))));
            assertFalse(json.valueToTree(DesktopPartyReviews.inspect(session, mapped).queue())
                    .at("/cases/0").has("sharedCustomerCif"));
        }
    }

    @Test void supportsPartialDecisionsAndSeparateHoldersWithinTheSameOriginalGroup() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "B00000000"), party("C2", "B-00000000"), party("C3", "INVALID"))))) {
            var first = decision(List.of("cliente:1"), "cliente:1", "DNI", "12345678Z");
            DesktopPartyReviews partial = DesktopPartyReviews.inspect(session, plan(session, List.of(first)));
            assertEquals(2, partial.unresolvedCount());
            var second = decision(List.of("cliente:2"), "cliente:2", "CIF", "B00000000");
            DesktopPartyReviews resolvedGroup = DesktopPartyReviews.inspect(session, plan(session, List.of(first, second)));
            assertEquals(1, resolvedGroup.unresolvedCount());
            assertTrue(resolvedGroup.reviewed("cliente", "C1"));
            assertFalse(resolvedGroup.reviewed("proveedor", "C1"));
            assertEquals("F-01", json.valueToTree(resolvedGroup.queue()).at("/cases/0/id").asText());
            assertTrue(json.valueToTree(resolvedGroup.queue()).at("/cases/0/resolved").asBoolean());
        }
    }

    @Test void mergeUsesOneOwnerAndCopiesCanonicalDecisionToEveryMember() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "B00000000"), party("C2", "B-00000000"))))) {
            DesktopPartyReviews reviews = DesktopPartyReviews.inspect(session, plan(session, List.of(
                    decision(List.of("cliente:1", "cliente:2"), "cliente:2", "CIF", " b-00000000 "))));
            assertEquals(0, reviews.unresolvedCount());
            assertEquals("cliente:2", reviews.reviewForRow("cliente:1").primary());
            assertEquals("B00000000", reviews.reviewForRow("cliente:1").documentNumber());
            assertEquals(reviews.reviewForRow("cliente:1"), reviews.reviewForRow("cliente:2"));
        }
    }

    @Test void rejectsCrossGroupCrossRoleDuplicateMembersMissingRowsAndTamperedCopy() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "B00000000"), party("C2", "12345678Z")),
                "proveedor", List.of(party("S1", "B00000000"))))) {
            assertCode("PLAN_PARTY_REVIEW_ORIGINAL_GROUP_MISMATCH", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(decision(List.of("cliente:1", "cliente:2"), "cliente:1", "CIF", "B00000000")))));
            assertCode("PLAN_PARTY_REVIEW_ROLE_INVALID", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(decision(List.of("cliente:1", "proveedor:1"), "cliente:1", "CIF", "B00000000")))));
            var one = decision(List.of("cliente:1"), "cliente:1", "CIF", "B00000000");
            assertCode("PLAN_PARTY_REVIEW_MEMBER_DUPLICATE", () -> DesktopPartyReviews.inspect(session, plan(session, List.of(one, one))));
            assertCode("PLAN_PARTY_REVIEW_ROW_MISSING_OR_OMITTED", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(decision(List.of("cliente:99"), "cliente:99", "CIF", "B00000000")))));
            ObjectNode mismatched = (ObjectNode) plan(session, List.of(one)); mismatched.put("sourceSha256", "0".repeat(64));
            assertCode("PLAN_SOURCE_MISMATCH", () -> DesktopPartyReviews.inspect(session, mismatched));
        }
    }

    @Test void rejectsEffectiveCanonicalCollisionsAndAmbiguousSourceIds() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "A"), party("C2", "B-00000000"))))) {
            assertCode("PLAN_PARTY_REVIEW_EFFECTIVE_DOCUMENT_COLLISION", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(decision(List.of("cliente:1"), "cliente:1", "CIF", "B00000000")))));
        }
        try (var session = open(Map.of("cliente", List.of(party("C1", "A"), party("C1", "A"))))) {
            assertCode("PLAN_PARTY_REVIEW_SOURCE_ID_AMBIGUOUS", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(decision(List.of("cliente:1", "cliente:2"), "cliente:1", "CIF", "B00000000")))));
        }
    }

    @Test void validProfileMappingsDoNotReopenIndividualCasesAndInvalidControlDoes() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "B00000000"), party("C2", "12345678Z"))))) {
            ObjectNode plan = (ObjectNode) plan(session, List.of());
            plan.set("rules", json.valueToTree(List.of(Map.of("id", "fiscal", "type", "FIELD_MAPPING", "table", "cliente",
                    "constantValue", "NIF", "targetField", "targetDocumentType"))));
            assertEquals(0, json.valueToTree(DesktopPartyReviews.inspect(session, plan).queue()).path("total").asInt());
            plan.set("rules", json.valueToTree(List.of(Map.of("id", "fiscal", "type", "FIELD_MAPPING", "table", "cliente",
                    "constantValue", "DNI", "targetField", "targetDocumentType"))));
            assertEquals(1, DesktopPartyReviews.inspect(session, plan).unresolvedCount());
        }
    }

    @Test void evidenceUsesRoleSpecificIdsAndCacheRefreshesWhenSessionOpensAnotherCopy() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("SAME", "A")), "proveedor", List.of(party("SAME", "B")),
                "factura", List.of(Map.of("DocumentoNo", "1", "EmpresaID", "SAME"), Map.of("DocumentoNo", "2", "EmpresaID", "SAME")),
                "albaranproveedor", List.of(Map.of("DocumentoNo", "3", "EmpresaID", "SAME")),
                "clientesucursal", List.of(Map.of("EmpresaID", "SAME", "Domicilio", "Sucursal sintética"))))) {
            JsonNode first = json.valueToTree(DesktopPartyReviews.inspect(session, plan(session, List.of())).queue());
            assertEquals(2, first.at("/cases/0/members/0/documentCount").asInt());
            assertEquals(1, first.at("/cases/1/members/0/documentCount").asInt());
            assertTrue(first.at("/cases/0/members/0/addresses").toString().contains("Sucursal sintética"));
            assertFalse(first.at("/cases/1/members/0/addresses").toString().contains("Sucursal sintética"));
            assertEquals(first, json.valueToTree(DesktopPartyReviews.inspect(session, plan(session, List.of())).queue()));
            Path next = archive(Map.of("cliente", List.of(party("SAME", "A")))); session.open(next);
            assertEquals(0, json.valueToTree(DesktopPartyReviews.inspect(session, plan(session, List.of())).queue()).at("/cases/0/members/0/documentCount").asInt());
        }
    }

    @Test void queuePaginationDoesNotHideUnresolvedCounts() throws Exception {
        List<Map<String, String>> rows = java.util.stream.IntStream.rangeClosed(1, 205).mapToObj(i -> party("C" + i, "DOCUMENT" + i)).toList();
        try (var session = open(Map.of("cliente", rows))) {
            DesktopPartyReviews reviews = DesktopPartyReviews.inspect(session, plan(session, List.of()));
            assertEquals(205, reviews.unresolvedCount());
            JsonNode first = json.valueToTree(reviews.queue());
            assertEquals(100, first.path("cases").size()); assertTrue(first.path("hasMore").asBoolean());
            JsonNode last = json.valueToTree(reviews.queue(2, 100));
            assertEquals(5, last.path("cases").size()); assertEquals("F-201", last.at("/cases/0/id").asText());
        }
    }

    @Test void strictDecisionShapeRejectsNullArraysUnexpectedFieldsAndBadTypes() {
        for (String raw : List.of("{\"partyReviews\":null}", "{\"partyReviews\":{}}", "{\"partyReviews\":[null]}"))
            assertThrows(IllegalArgumentException.class, () -> DesktopPartyReviews.validateShape(json.readTree(raw)));
        Map<String, Object> review = new LinkedHashMap<>(decision(List.of("cliente:1"), "cliente:1", "CIF", "B00000000"));
        review.put("approved", true);
        assertCode("PLAN_PARTY_REVIEW_FIELD_INVALID", () -> DesktopPartyReviews.validateShape(json.valueToTree(Map.of("partyReviews", List.of(review)))));
        review.remove("approved"); review.put("legalName", 123);
        assertCode("PLAN_PARTY_REVIEW_VALUE_INVALID", () -> DesktopPartyReviews.validateShape(json.valueToTree(Map.of("partyReviews", List.of(review)))));
    }

    @Test void omittedMastersCannotBeReintroducedByAReviewAndDoNotAppearInTheQueue() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", ""), party("C2", ""))))) {
            ObjectNode plan = (ObjectNode) plan(session, List.of());
            plan.set("sourceOnlyParties", json.valueToTree(Map.of("cliente", List.of(1))));
            assertEquals(1, json.valueToTree(DesktopPartyReviews.inspect(session, plan).queue()).path("total").asInt());
            plan.set("partyReviews", json.valueToTree(List.of(decision(List.of("cliente:1"), "cliente:1", "CIF", "B00000000"))));
            assertCode("PLAN_PARTY_REVIEW_ROW_MISSING_OR_OMITTED", () -> DesktopPartyReviews.inspect(session, plan));
        }
    }

    @Test void missingDocumentsAreNotACommonOriginalGroupAndResolvedIndividualsKeepTheirReference() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", ""), party("C2", ""))))) {
            assertCode("PLAN_PARTY_REVIEW_ORIGINAL_GROUP_MISMATCH", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(decision(List.of("cliente:1", "cliente:2"), "cliente:1", "CIF", "B00000000")))));
            JsonNode cases = json.valueToTree(DesktopPartyReviews.inspect(session,
                    plan(session, List.of(decision(List.of("cliente:1"), "cliente:1", "CIF", "B00000000")))).queue()).path("cases");
            assertEquals("F-01", cases.at("/0/id").asText());
            assertTrue(cases.at("/0/resolved").asBoolean());
            assertEquals("F-02", cases.at("/1/id").asText());
            assertFalse(cases.at("/1/resolved").asBoolean());
        }
    }

    private Map<String, String> party(String id, String document) {
        return Map.of("EmpresaID", id, "NombreES", "Titular sintético " + id, "CIF", document, "Domicilio", "Calle sintética " + id);
    }
    private Map<String, Object> decision(List<String> members, String primary, String type, String number) {
        return Map.of("members", members, "primary", primary, "legalName", "Titular revisado sintético", "documentType", type, "documentNumber", number);
    }
    private JsonNode plan(DesktopMigrationSession session, List<?> reviews) {
        return json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(), "rules", List.of(), "partyReviews", reviews));
    }
    private Path archive(Map<String, List<Map<String, String>>> tables) throws Exception {
        Path path = temporary.resolve("synthetic-" + java.util.UUID.randomUUID() + ".BHB");
        MasterDataTestFixtures.createArchive(path, tables); return path;
    }
    private DesktopMigrationSession open(Map<String, List<Map<String, String>>> tables) throws Exception {
        DesktopMigrationSession session = new DesktopMigrationSession(json); session.open(archive(tables)); return session;
    }
    private void assertCode(String code, org.junit.jupiter.api.function.Executable action) {
        assertEquals(code, assertThrows(IllegalArgumentException.class, action).getMessage());
    }
}
