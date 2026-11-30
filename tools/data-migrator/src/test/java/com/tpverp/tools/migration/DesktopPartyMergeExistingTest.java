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

class DesktopPartyMergeExistingTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void explicitMergeKeepsCleanDestinationAndOriginalCaseLabelsAndDoesNotLoseAddresses() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C166", "ERRONEOUS"), party("C359", "B00000000"), party("C400", "ANOTHER-ERROR"))))) {
            var before = DesktopPartyReviews.inspect(session, plan(session, List.of()));
            JsonNode targets = json.valueToTree(before.targets(" b.000/000-00 "));
            assertEquals("cliente:2", targets.at("/targets/0/primary").asText());
            assertEquals(List.of("cliente:2"), json.convertValue(targets.at("/targets/0/members"), List.class));
            var plan = plan(session, List.of(merge("cliente:2", List.of("cliente:1", "cliente:2"), "CIF", "B.000/000-00")));
            var reviews = DesktopPartyReviews.inspect(session, plan);
            assertEquals("cliente:2", reviews.reviewForRow("cliente:1").primary());
            assertEquals("B00000000", reviews.reviewForRow("cliente:1").documentNumber());
            JsonNode after = json.valueToTree(reviews.queue());
            assertEquals(2, after.path("total").asInt());
            assertEquals("F-01", after.at("/cases/0/id").asText());
            assertTrue(after.at("/cases/0/resolved").asBoolean());
            assertEquals("F-02", after.at("/cases/1/id").asText());
            var safety = DesktopPartyImportSafety.inspect(session, plan, reviews, DesktopPartyOmissions.inspect(session, plan));
            safety.requireSafe();
            assertEquals(2, safety.addressCount("cliente:2"));
            assertEquals("C359", safety.primary("cliente", "C166").source().get("EmpresaID"));
        }
    }

    @Test void expandedDecisionIncludesEverySelectedDestinationMemberAndKeepsUnrelatedDecisions() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C3", "B00000000"), party("C4", "B-00000000"),
                party("C256", "MISTYPED"), party("C99", "OTHER"))))) {
            var destination = decision("cliente:1", List.of("cliente:1", "cliente:2"), "CIF", "B00000000");
            var other = decision("cliente:4", List.of("cliente:4"), "DNI", "12345678Z");
            var before = DesktopPartyReviews.inspect(session, plan(session, List.of(destination, other)));
            JsonNode targets = json.valueToTree(before.targets("B00000000"));
            assertEquals(2, targets.at("/targets/0/members").size());
            var merged = merge("cliente:1", List.of("cliente:1", "cliente:2", "cliente:3"), "CIF", "B00000000");
            var after = DesktopPartyReviews.inspect(session, plan(session, List.of(merged, other)));
            assertEquals(0, after.unresolvedCount());
            assertEquals(3, after.reviewForRow("cliente:3").members().size());
            assertEquals("cliente:4", after.reviewForRow("cliente:4").primary());
            // A forgotten destination member is never absorbed implicitly, even with the merge flag.
            assertCode("PLAN_PARTY_REVIEW_EFFECTIVE_DOCUMENT_COLLISION", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(merge("cliente:1", List.of("cliente:1", "cliente:3"), "CIF", "B00000000"), other))));
        }
    }

    @Test void historyOnlyChoiceReservesItsCaseNumberAcrossLaterCrossGroupMerge() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "UNKNOWN"), party("C166", "ERROR"), party("C359", "B00000000")),
                "ticket", List.of(HistoricalDocumentTestFixtures.ticket("T1", "2026-08-20", "C1", "0.00", "0.00", "0", "", "0"))))) {
            ObjectNode plan = plan(session, List.of(merge("cliente:3", List.of("cliente:2", "cliente:3"), "CIF", "B00000000")));
            plan.set("historyOnlyCustomers", json.valueToTree(List.of(1)));
            JsonNode queue = json.valueToTree(DesktopPartyReviews.inspect(session, plan).queue());
            assertEquals(1, queue.path("total").asInt());
            assertEquals("F-02", queue.at("/cases/0/id").asText());
            assertEquals("cliente:2", queue.at("/cases/0/members/0/rowId").asText());
        }
    }

    @Test void noFlagStillRejectsCrossGroupAndStrictFlagRejectsNonTrueValues() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "ERROR"), party("C2", "B00000000"))))) {
            var review = decision("cliente:2", List.of("cliente:1", "cliente:2"), "CIF", "B00000000");
            assertCode("PLAN_PARTY_REVIEW_ORIGINAL_GROUP_MISMATCH", () -> DesktopPartyReviews.inspect(session, plan(session, List.of(review))));
            for (Object invalid : new Object[]{false, "true", 1, null}) {
                var modified = new LinkedHashMap<>(review); modified.put("mergeIntoExisting", invalid);
                assertCode("PLAN_PARTY_REVIEW_MERGE_FLAG_INVALID", () -> DesktopPartyReviews.inspect(session, plan(session, List.of(modified))));
            }
        }
    }

    @Test void primaryMustBeTheAnchoredDestinationAndCannotInventOrRelabelAFiscalIdentity() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "ERROR"), party("C2", "B00000000"))))) {
            assertCode("PLAN_PARTY_REVIEW_MERGE_TARGET_UNANCHORED", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(merge("cliente:1", List.of("cliente:1", "cliente:2"), "CIF", "B00000000")))));
            assertCode("PLAN_PARTY_REVIEW_MERGE_TARGET_UNANCHORED", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(merge("cliente:2", List.of("cliente:1", "cliente:2"), "CIF", "A00000000")))));
            for (String type : List.of("OTRO", "PASAPORTE"))
                assertCode("PLAN_PARTY_REVIEW_MERGE_FISCAL_REQUIRED", () -> DesktopPartyReviews.inspect(session,
                        plan(session, List.of(merge("cliente:2", List.of("cliente:1", "cliente:2"), type, "B00000000")))));
        }
    }

    @Test void arbitraryEffectiveMappingCannotManufactureAnAnchorAndLookupDoesNotExposeCatalogue() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", "ERROR"), party("C2", "ALSO-ERROR"))))) {
            ObjectNode plan = plan(session, List.of());
            plan.withArray("rules").add(json.valueToTree(Map.of("id", "fake", "table", "cliente", "type", "FIELD_MAPPING",
                    "targetField", "targetDocumentNumber", "constantValue", "B00000000")));
            assertEquals(0, json.valueToTree(DesktopPartyReviews.inspect(session, plan).targets("B00000000")).path("targets").size());
            plan.set("partyReviews", json.valueToTree(List.of(merge("cliente:2", List.of("cliente:1", "cliente:2"), "CIF", "B00000000"))));
            assertCode("PLAN_PARTY_REVIEW_MERGE_TARGET_UNANCHORED", () -> DesktopPartyReviews.inspect(session, plan));
        }
        try (var session = open(Map.of("cliente", List.of(party("C1", "B00000000"))))) {
            var reviews = DesktopPartyReviews.inspect(session, plan(session, List.of()));
            for (String invalid : new String[]{null, "", " ", "B00000001", "FR123", "B00000000\n"})
                assertCode("PARTY_REVIEW_TARGET_DOCUMENT_INVALID", () -> reviews.targets(invalid));
            assertEquals(0, json.valueToTree(reviews.targets("A00000000")).path("targets").size());
        }
    }

    @Test void rejectsSuppliersCrossRoleMissingOmittedAmbiguousAndOverlappingMembers() throws Exception {
        try (var session = open(Map.of("cliente", List.of(party("C1", ""), party("C2", "B00000000")),
                "proveedor", List.of(party("S1", "ERROR"), party("S2", "B00000000"))))) {
            assertCode("PLAN_PARTY_REVIEW_MERGE_CUSTOMER_ONLY", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(merge("proveedor:2", List.of("proveedor:1", "proveedor:2"), "CIF", "B00000000")))));
            assertCode("PLAN_PARTY_REVIEW_ROLE_INVALID", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(merge("cliente:2", List.of("proveedor:1", "cliente:2"), "CIF", "B00000000")))));
            assertCode("PLAN_PARTY_REVIEW_ROW_MISSING_OR_OMITTED", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(merge("cliente:2", List.of("cliente:99", "cliente:2"), "CIF", "B00000000")))));
            var merge = merge("cliente:2", List.of("cliente:1", "cliente:2"), "CIF", "B00000000");
            ObjectNode omitted = plan(session, List.of(merge));
            omitted.set("sourceOnlyParties", json.valueToTree(Map.of("cliente", List.of(1))));
            assertCode("PLAN_PARTY_REVIEW_ROW_MISSING_OR_OMITTED", () -> DesktopPartyReviews.inspect(session, omitted));
            assertCode("PLAN_PARTY_REVIEW_MEMBER_DUPLICATE", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(merge, decision("cliente:2", List.of("cliente:2"), "CIF", "B00000000")))));
        }
        try (var session = open(Map.of("cliente", List.of(party("C1", "ERROR"), party("C1", "B00000000"))))) {
            assertCode("PLAN_PARTY_REVIEW_SOURCE_ID_AMBIGUOUS", () -> DesktopPartyReviews.inspect(session,
                    plan(session, List.of(merge("cliente:2", List.of("cliente:1", "cliente:2"), "CIF", "B00000000")))));
        }
    }

    private static Map<String, String> party(String id, String document) {
        return Map.of("EmpresaID", id, "NombreES", "Synthetic " + id, "CIF", document, "Domicilio", "Address " + id, "CountryID", "ES");
    }
    private static Map<String, Object> decision(String primary, List<String> members, String type, String document) {
        return Map.of("primary", primary, "members", members, "documentType", type, "documentNumber", document, "legalName", "Existing destination");
    }
    private static Map<String, Object> merge(String primary, List<String> members, String type, String document) {
        var value = new LinkedHashMap<>(decision(primary, members, type, document)); value.put("mergeIntoExisting", true); return value;
    }
    private ObjectNode plan(DesktopMigrationSession session, List<?> reviews) {
        return json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(), "partyReviews", reviews,
                "rules", List.of(Map.of("id", "ct", "type", "FIELD_MAPPING", "table", "cliente", "targetField", "targetDocumentType", "constantValue", "NIF"))));
    }
    private DesktopMigrationSession open(Map<String, List<Map<String, String>>> tables) throws Exception {
        var path = temporary.resolve("merge-" + java.util.UUID.randomUUID() + ".BHB");
        MasterDataTestFixtures.createArchive(path, tables);
        var session = new DesktopMigrationSession(json); session.open(path); return session;
    }
    private void assertCode(String code, org.junit.jupiter.api.function.Executable action) {
        assertEquals(code, assertThrows(IllegalArgumentException.class, action).getMessage());
    }
}
