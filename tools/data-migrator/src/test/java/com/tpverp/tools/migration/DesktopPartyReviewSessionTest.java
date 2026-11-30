package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Public session command boundary: only synthetic copies and profiles. */
class DesktopPartyReviewSessionTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void serializedPartialProfileRoundTripsAcrossSessionsAndKeepsCaseReferences() throws Exception {
        Path archive = source(List.of(party("1", "SOURCE-A", "0"), party("2", "SOURCE-A", "0"), party("3", "SOURCE-B", "0")));
        Path profile = temporary.resolve("synthetic-profile.json");
        JsonNode expected;
        try (var session = new DesktopMigrationSession()) {
            session.open(archive);
            JsonNode plan = plan(session, List.of(review(List.of("cliente:1", "cliente:2"), "cliente:2", "B00000000")));
            expected = page(session, plan, List.of("cliente:1", "cliente:2"));
            assertTrue(expected.at("/cases/0/resolved").asBoolean());
            assertFalse(expected.at("/cases/1/resolved").asBoolean());
            assertEquals("F-02", expected.at("/cases/1/id").asText());
            Files.writeString(profile, json.writeValueAsString(Map.of("format", "synthetic", "plan", plan)));
        }
        try (var session = new DesktopMigrationSession()) {
            session.open(archive);
            JsonNode loadedPlan = json.readTree(Files.readString(profile)).path("plan");
            assertEquals(expected, page(session, loadedPlan, List.of("cliente:1", "cliente:2")));
            assertEquals("cliente:2", session.partyReviews(loadedPlan).reviewForRow("cliente:1").primary());
        }
    }

    @Test void validateMembersRejectsUnsafeSelectedGroupButNotUnrelatedCases() throws Exception {
        Path archive = source(List.of(party("1", "SOURCE-A", "0"), party("2", "SOURCE-B", "0"), party("3", "SOURCE-B", "5")));
        try (var session = new DesktopMigrationSession()) {
            session.open(archive);
            JsonNode plan = plan(session, List.of(review(List.of("cliente:1"), "cliente:1", "12345678Z"),
                    review(List.of("cliente:2", "cliente:3"), "cliente:2", "B00000000")));
            assertDoesNotThrow(() -> page(session, plan, List.of("cliente:1")));
            for (String row : List.of("cliente:2", "cliente:3")) assertEquals("PARTY_REVIEW_ECONOMIC_STATE_CONFLICT",
                    assertThrows(IllegalArgumentException.class, () -> page(session, plan, List.of(row))).getMessage());
        }
    }

    @Test void validateMembersRejectsMalformedDuplicateMissingAndUnreviewedRows() throws Exception {
        Path archive = source(List.of(party("1", "SOURCE-A", "0"), party("2", "SOURCE-B", "0")));
        try (var session = new DesktopMigrationSession()) {
            session.open(archive);
            JsonNode plan = plan(session, List.of(review(List.of("cliente:1"), "cliente:1", "B00000000")));
            for (Object members : List.of(List.of(), List.of("cliente:1", "cliente:1"), List.of("cliente:2"),
                    List.of("cliente:99"), "cliente:1", List.of(1))) {
                JsonNode args = json.valueToTree(Map.of("plan", plan, "validateMembers", members));
                assertEquals("PLAN_PARTY_REVIEW_MEMBERS_INVALID",
                        assertThrows(IllegalArgumentException.class, () -> session.dispatch("PARTY_REVIEW", args)).getMessage());
            }
        }
    }

    @Test void manuallyMappedInvalidSpanishControlRemainsBlockingInSimulation() throws Exception {
        try (var session = new DesktopMigrationSession()) {
            session.open(source(List.of(party("1", "B00000001", "0"))));
            JsonNode plan = json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(), "rules", List.of(
                    Map.of("id", "fiscal", "type", "FIELD_MAPPING", "table", "cliente", "constantValue", "CIF", "targetField", "targetDocumentType"))));
            JsonNode result = json.valueToTree(session.simulate(plan, null));
            assertFalse(result.path("accepted").asBoolean());
            assertTrue(java.util.stream.StreamSupport.stream(result.path("issues").spliterator(), false)
                    .anyMatch(issue -> "FISCAL_DOCUMENT_INVALID".equals(issue.path("code").asText())));
        }
    }

    private JsonNode page(DesktopMigrationSession session, JsonNode plan, List<String> members) {
        return json.valueToTree(session.dispatch("PARTY_REVIEW", json.valueToTree(Map.of("plan", plan, "validateMembers", members))));
    }
    private JsonNode plan(DesktopMigrationSession session, List<?> reviews) {
        return json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(), "rules", List.of(), "partyReviews", reviews));
    }
    private Map<String, Object> review(List<String> members, String primary, String number) {
        return Map.of("members", members, "primary", primary, "legalName", "Synthetic reviewed party", "documentType", "NIF", "documentNumber", number);
    }
    private Map<String, String> party(String id, String document, String discount) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("EmpresaID", id); row.put("CIF", document); row.put("NombreES", "Synthetic party " + id);
        row.put("Descuento", discount); row.put("MaxSobregiro", "0"); row.put("Bloqueado", "0");
        row.put("CountryID", "ES"); row.put("Domicilio", "Synthetic street " + id);
        return row;
    }
    private Path source(List<Map<String, String>> rows) throws Exception {
        Path path = temporary.resolve("synthetic-" + java.util.UUID.randomUUID() + ".BHB");
        MasterDataTestFixtures.createArchive(path, Map.of("cliente", rows)); return path;
    }
}
