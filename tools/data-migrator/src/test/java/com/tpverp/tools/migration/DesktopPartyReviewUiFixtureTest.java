package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** Opt-in, synthetic-only fixture for packaged Electron UI smoke; never connects to a DB. */
class DesktopPartyReviewUiFixtureTest {
    @Test void createFixtureForPackagedSmoke() throws Exception {
        String output = System.getenv("TPV_PARTY_REVIEW_UI_FIXTURE_DIR");
        if (output == null || output.isBlank()) return;
        Path directory = Path.of(output).toAbsolutePath().normalize();
        Files.createDirectories(directory);
        Path archive = directory.resolve("party-review-synthetic.BHB");
        assertFalse(Files.exists(archive), "Fixture output already exists");
        MasterDataTestFixtures.createArchive(archive, Map.of("cliente", List.of(
                party("1", "B00000000"), party("2", "B00000000"), party("3", "SOURCE-B"))));
        var json = JsonMapper.builder().build();
        try (var session = new DesktopMigrationSession()) {
            session.open(archive);
            var plan = json.valueToTree(Map.of("version", 1, "sourceSha256", session.sourceSha256(), "rules", List.of()));
            var queue = json.valueToTree(session.dispatch("PARTY_REVIEW", json.valueToTree(Map.of("plan", plan))));
            assertEquals(2, queue.path("total").asInt());
            assertEquals(2, queue.path("cases").path(0).path("members").size());
        }
    }

    private Map<String, String> party(String id, String document) {
        Map<String, String> row = new LinkedHashMap<>();
        row.put("EmpresaID", id);
        row.put("CIF", document);
        row.put("NombreES", "Synthetic party " + id);
        row.put("Descuento", "0");
        row.put("MaxSobregiro", "0");
        row.put("Bloqueado", "0");
        row.put("CountryID", "ES");
        row.put("Domicilio", "Synthetic street " + id);
        return row;
    }
}
