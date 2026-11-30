package com.tpverp.tools.migration;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Explicit test-only utility; writes exclusively synthetic data and never opens PostgreSQL. */
public final class DesktopMigrationUiFixtureMain {
    private DesktopMigrationUiFixtureMain() {}

    public static void main(String[] args) throws Exception {
        if (args.length != 1) throw new IllegalArgumentException("FIXTURE_OUTPUT_DIRECTORY_REQUIRED");
        Path directory = Path.of(args[0]).toAbsolutePath().normalize();
        Files.createDirectories(directory);
        Path archive = directory.resolve("migration-ui-synthetic.BHB");
        Path planFile = directory.resolve("migration-ui-plan.json");
        Path resolutionFile = directory.resolve("migration-ui-resolutions.json");
        if (Files.exists(archive) || Files.exists(planFile) || Files.exists(resolutionFile))
            throw new IllegalArgumentException("FIXTURE_OUTPUT_ALREADY_EXISTS");
        Path temporary = Files.createTempDirectory("migration-ui-synthetic-");
        Path temporaryArchive = temporary.resolve("source.BHB");
        try (var session = new DesktopMigrationSession()) {
            DesktopImportPostgreSqlTest.createSource(temporaryArchive);
            session.open(temporaryArchive);
            var json = JsonMapper.builder().build();
            var plan = json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[
                        {"id":"swap","table":"articulo","type":"PRODUCT_IDENTIFIER","mode":"SWAP"},
                        {"id":"taxes","table":"articulo","type":"FIELD_MAPPING","sourceField":"ArticuloID",
                         "targetField":"targetTaxesIncluded","mapping":{"000001":"true"}},
                        {"id":"offer-mode","table":"articulo","type":"FIELD_MAPPING","targetField":"targetPriceUseMode","constantValue":"OFFER_PRICE"},
                        {"id":"offer-start","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferStartsOn","constantValue":"2026-08-20"},
                        {"id":"offer-end","table":"articulo","type":"FIELD_MAPPING","targetField":"targetOfferEndsOn","constantValue":"2026-12-31"},
                        {"id":"points","table":"punto","type":"POINTS_TO_LOYALTY","pointsField":"Saldo",
                         "customerField":"ClienteID","pointsPerUnit":"20","eurosPerUnit":"1","destination":"LOYALTY"}
                    ]}
                    """.formatted(session.sourceSha256()));
            var resolution = json.valueToTree(session.resolutions());
            for (var party : resolution.path("parties")) {
                ((ObjectNode) party).put("resolvedDocumentType", "OTRO");
                ((ObjectNode) party).put("resolvedDocumentNumber",
                        "FIXTURE-" + party.path("kind").asText() + "-" + party.path("sourceId").asText());
            }
            var simulation = json.valueToTree(session.simulate(plan, resolution));
            if (!simulation.path("accepted").asBoolean(false))
                throw new IllegalStateException("FIXTURE_SIMULATION_REJECTED");
            Files.writeString(planFile, json.writerWithDefaultPrettyPrinter().writeValueAsString(plan),
                    StandardOpenOption.CREATE_NEW);
            Files.writeString(resolutionFile, json.writerWithDefaultPrettyPrinter().writeValueAsString(resolution),
                    StandardOpenOption.CREATE_NEW);
            Files.copy(temporaryArchive, archive);
            System.out.println("SYNTHETIC_FIXTURE_READY");
        } finally {
            Files.deleteIfExists(temporaryArchive);
            Files.delete(temporary);
        }
    }
}
