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

class DesktopColumnMappingTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();
    private final DesktopMigrationTransform engine = new DesktopMigrationTransform();
    private final Map<String, List<String>> schema = Map.of("cliente", List.of("EmpresaID", "NombreES", "NombreCN", "Email", "Password", "Usuario"),
            "ticket", List.of("Total"), "punto", List.of("Saldo"));

    @Test void publishesOnlyWriterBackedTargetsAndProtectsCredentialsAndHistory() throws Exception {
        Path archive = temporary.resolve("catalog.BHB");
        MasterDataTestFixtures.createArchive(archive, Map.of(
                "cliente", List.of(Map.of("EmpresaID", "C1", "NombreES", "Name", "Password", "secret", "Usuario", "tech")),
                "ticket", List.of(Map.of("Total", "10")), "punto", List.of(Map.of("Saldo", "20"))));
        try (var session = new DesktopMigrationSession()) {
            JsonNode opened = json.valueToTree(session.open(archive));
            for (JsonNode table : opened.path("tables")) {
                if (table.path("name").asText().equals("cliente")) {
                    assertTrue(table.path("mappingTargets").toString().contains("targetEmail"));
                    assertFalse(table.path("mappingTargets").toString().contains("targetId"));
                    for (JsonNode column : table.path("columns")) {
                        String name = column.path("name").asText();
                        if (name.equals("Password")) assertEquals("CREDENTIAL_FIELD", column.path("protectedReason").asText());
                        if (name.equals("Usuario")) assertEquals("TECHNICAL_FIELD", column.path("protectedReason").asText());
                        if (name.equals("NombreES")) assertEquals("targetName", column.path("defaultTargetFields").get(0).asText());
                    }
                } else assertTrue(table.path("mappingTargets").isEmpty());
            }
        }
    }

    @Test void assignsKnownFieldsAndPreservesOriginalInternalIdentity() {
        JsonNode plan = plan("""
                [{"id":"name","type":"COLUMN_MAPPING","table":"cliente","sourceField":"NombreCN","targetField":"targetName"},
                 {"id":"email","type":"COLUMN_MAPPING","table":"cliente","sourceField":"Email","targetField":"targetEmail"}]
                """);
        engine.validatePlan(plan, "A".repeat(64), schema);
        var source = new LinkedHashMap<>(Map.of("EmpresaID", "0001", "NombreES", "Original", "NombreCN", " Nuevo ", "Email", " "));
        var preview = engine.apply("cliente", "cliente:1", source, plan);
        assertEquals("Nuevo", preview.result().get("targetName"));
        assertTrue(preview.result().containsKey("targetEmail"));
        assertNull(preview.result().get("targetEmail"));
        assertEquals("0001", preview.result().get("EmpresaID"));
        assertEquals(source, preview.source());
        assertTrue(preview.issues().isEmpty());
    }

    @Test void rejectsUnknownProtectedReadOnlyDuplicateAndScopedMappings() {
        for (String[] mapping : List.of(new String[]{"cliente", "Password", "targetName"},
                new String[]{"cliente", "Usuario", "targetName"}, new String[]{"cliente", "Unknown", "targetName"},
                new String[]{"cliente", "NombreES", "EmpresaID"}, new String[]{"cliente", "NombreES", "targetCreditLimit"},
                new String[]{"ticket", "Total", "targetName"}, new String[]{"punto", "Saldo", "targetName"})) {
            JsonNode plan = plan("[{\"id\":\"a\",\"type\":\"COLUMN_MAPPING\",\"table\":\"%s\",\"sourceField\":\"%s\",\"targetField\":\"%s\"}]".formatted((Object[]) mapping));
            assertThrows(IllegalArgumentException.class, () -> engine.validatePlan(plan, "A".repeat(64), schema));
        }
        String first = "{\"id\":\"a\",\"type\":\"COLUMN_MAPPING\",\"table\":\"cliente\",\"sourceField\":\"NombreES\",\"targetField\":\"targetName\"}";
        for (String second : List.of(
                "{\"id\":\"b\",\"type\":\"COLUMN_MAPPING\",\"table\":\"cliente\",\"sourceField\":\"NombreES\",\"targetField\":\"targetEmail\"}",
                "{\"id\":\"b\",\"type\":\"COLUMN_MAPPING\",\"table\":\"cliente\",\"sourceField\":\"NombreCN\",\"targetField\":\"targetName\"}",
                "{\"id\":\"b\",\"type\":\"FIELD_MAPPING\",\"table\":\"cliente\",\"constantValue\":\"Other\",\"targetField\":\"targetName\"}")) {
            assertThrows(IllegalArgumentException.class, () -> engine.validatePlan(plan("[" + first + "," + second + "]"), "A".repeat(64), schema));
        }
        for (String extra : List.of("\"selection\":{}", "\"constantValue\":\"x\"", "\"mapping\":{}")) {
            JsonNode scoped = plan("[" + first.substring(0, first.length() - 1) + "," + extra + "}]");
            assertThrows(IllegalArgumentException.class, () -> engine.validatePlan(scoped, "A".repeat(64), schema));
        }
    }

    @Test void invalidValuesBlockBothRowsAndSimulationBeforeWriting() throws Exception {
        Path archive = temporary.resolve("values.BHB");
        MasterDataTestFixtures.createArchive(archive, Map.of("cliente", List.of(Map.of("EmpresaID", "C1", "NombreES", "Valid", "NombreCN", "x".repeat(256), "Email", ""))));
        try (var session = new DesktopMigrationSession()) {
            session.open(archive);
            JsonNode plan = json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[
                      {"id":"a","type":"COLUMN_MAPPING","table":"cliente","sourceField":"NombreCN","targetField":"targetName"}]}
                    """.formatted(session.sourceSha256()));
            var rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "cliente", "plan", plan))));
            assertTrue(rows.at("/rows/0/issues").toString().contains("MAPPING_VALUE_TOO_LONG"));
            var simulation = json.valueToTree(session.simulate(plan, null));
            assertFalse(simulation.path("accepted").asBoolean());
            assertTrue(simulation.path("issues").toString().contains("MAPPING_VALUE_TOO_LONG"));
            ((tools.jackson.databind.node.ObjectNode) plan.path("rules").get(0)).put("sourceField", "Email");
            rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "cliente", "plan", plan))));
            assertTrue(rows.at("/rows/0/issues").toString().contains("MAPPING_REQUIRED_VALUE_MISSING"));
        }
    }

    @Test void columnAssignmentReadsOriginalValueEvenAfterNumericTransformation() {
        JsonNode plan = plan("""
                [{"id":"round","type":"DECIMAL_ROUNDING","table":"articulo","fields":["PrecioDetalle"],"rounding":"HALF_UP"},
                 {"id":"name","type":"COLUMN_MAPPING","table":"articulo","sourceField":"PrecioDetalle","targetField":"targetName"}]
                """);
        engine.validatePlan(plan, "A".repeat(64), Map.of("articulo", List.of("ArticuloID", "PrecioDetalle")));
        var preview = engine.apply("articulo", "articulo:1", Map.of("ArticuloID", "001", "PrecioDetalle", "1.2345"), plan);
        assertEquals("1.2345", preview.result().get("targetName"));
        assertEquals("1.235", preview.result().get("PrecioDetalle"));
    }

    @Test void unresolvedReferencesAreRejectedByPreviewSimulationAndWriterIteration() throws Exception {
        Path archive = temporary.resolve("reference.BHB");
        MasterDataTestFixtures.createArchive(archive, Map.of("stock", List.of(Map.of("AlmacenID", "missing", "ArticuloID", "P1")),
                "almacen", List.of(Map.of("AlmacenID", "01", "NombreES", "Warehouse"))));
        try (var session = new DesktopMigrationSession()) {
            session.open(archive);
            JsonNode plan = json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[
                      {"id":"a","type":"COLUMN_MAPPING","table":"stock","sourceField":"AlmacenID","targetField":"targetWarehouseId"}]}
                    """.formatted(session.sourceSha256()));
            var rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "stock", "plan", plan))));
            assertTrue(rows.at("/rows/0/issues").toString().contains("MAPPING_REFERENCE_UNRESOLVED"));
            assertTrue(json.valueToTree(session.simulate(plan, null)).path("issues").toString().contains("MAPPING_REFERENCE_UNRESOLVED"));
            session.forEachTable("stock", plan, row -> assertTrue(row.issues().stream().anyMatch(issue -> issue.code().equals("MAPPING_REFERENCE_UNRESOLVED"))));
        }
    }

    @Test void mappedContactPhoneNeedsContactNameInsteadOfSilentlyBeingIgnored() {
        JsonNode plan = plan("""
                [{"id":"phone","type":"COLUMN_MAPPING","table":"proveedor","sourceField":"Telefono","targetField":"targetContactPhone"}]
                """);
        engine.validatePlan(plan, "A".repeat(64), Map.of("proveedor", List.of("Telefono", "PersonaContacto")));
        var preview = engine.apply("proveedor", "proveedor:1", Map.of("Telefono", "123", "PersonaContacto", ""), plan);
        assertTrue(preview.issues().stream().anyMatch(issue -> issue.code().equals("MAPPING_CONTACT_NAME_REQUIRED")));
        assertTrue(engine.apply("proveedor", "proveedor:1", Map.of("Telefono", "123", "PersonaContacto", "Contact"), plan).issues().isEmpty());
    }

    @Test void warehouseColumnMappingBlocksCollidingEffectiveStockKeysWithoutChangingQuantities() throws Exception {
        Path archive = temporary.resolve("stock-collision.BHB");
        MasterDataTestFixtures.createArchive(archive, Map.of(
                "stock", List.of(MasterDataTestFixtures.stock("01", "01", "3.000"), MasterDataTestFixtures.stock("02", "01", "5.000")),
                "almacen", List.of(Map.of("AlmacenID", "01", "NombreES", "First"), Map.of("AlmacenID", "02", "NombreES", "Second"))));
        try (var session = new DesktopMigrationSession()) {
            session.open(archive);
            JsonNode original = json.readTree("{\"version\":1,\"sourceSha256\":\"" + session.sourceSha256() + "\",\"rules\":[]}");
            JsonNode baseline = json.valueToTree(session.simulate(original, null));
            assertEquals(0, baseline.at("/counts/blocked").asLong());
            assertFalse(baseline.path("issues").toString().contains("STOCK_EFFECTIVE_KEY_COLLISION"));
            JsonNode mapped = json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[
                      {"id":"warehouse","type":"COLUMN_MAPPING","table":"stock","sourceField":"ArticuloID","targetField":"targetWarehouseId"}]}
                    """.formatted(session.sourceSha256()));
            JsonNode simulation = json.valueToTree(session.simulate(mapped, null));
            assertFalse(simulation.path("accepted").asBoolean());
            assertEquals(2, simulation.at("/counts/blocked").asLong());
            assertTrue(simulation.path("issues").toString().contains("STOCK_EFFECTIVE_KEY_COLLISION"));
            JsonNode rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "stock", "plan", mapped))));
            for (JsonNode row : rows.path("rows")) {
                assertEquals("01", row.at("/result/targetWarehouseId").asText());
                assertEquals("01", row.at("/source/ArticuloID").asText());
                assertTrue(row.path("issues").toString().contains("STOCK_EFFECTIVE_KEY_COLLISION"));
                assertFalse(row.path("issues").toString().contains("MAPPING_REFERENCE_UNRESOLVED"));
                assertEquals(row.at("/source/stock").asText(), row.at("/result/stock").asText());
            }
            assertEquals("02", rows.at("/rows/1/source/AlmacenID").asText());
            JsonNode differentPlan = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "stock", "plan", original))));
            assertFalse(differentPlan.toString().contains("STOCK_EFFECTIVE_KEY_COLLISION"));
            assertEquals(0, json.valueToTree(session.simulate(original, null)).at("/counts/blocked").asLong());
            JsonNode reset = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "stock", "plan", original))));
            assertFalse(reset.toString().contains("STOCK_EFFECTIVE_KEY_COLLISION"));
        }
    }

    @Test void fiscalMappingsMustAgreeWithCompletedResolutionAndConflictIsVisibleInRows() throws Exception {
        try (var session = new DesktopMigrationSession()) {
            Path source = DesktopImportPostgreSqlTest.createSource(temporary.resolve("fiscal-conflict.BHB")); session.open(source);
            JsonNode mapped = json.readTree("""
                    {"version":1,"sourceSha256":"%s","rules":[
                      {"id":"ct","type":"FIELD_MAPPING","table":"cliente","constantValue":"OTRO","targetField":"targetDocumentType"},
                      {"id":"cn","type":"COLUMN_MAPPING","table":"cliente","sourceField":"EmpresaID","targetField":"targetDocumentNumber"},
                      {"id":"st","type":"FIELD_MAPPING","table":"proveedor","constantValue":"OTRO","targetField":"targetDocumentType"},
                      {"id":"sn","type":"COLUMN_MAPPING","table":"proveedor","sourceField":"EmpresaID","targetField":"targetDocumentNumber"},
                      {"id":"taxes","type":"FIELD_MAPPING","table":"articulo","constantValue":"true","targetField":"targetTaxesIncluded"},
                      {"id":"offer","type":"FIELD_MAPPING","table":"articulo","constantValue":"NORMAL","targetField":"targetPriceUseMode"},
                      {"id":"points","type":"POINTS_TO_LOYALTY","table":"punto","pointsField":"Saldo","customerField":"ClienteID","pointsPerUnit":"20","eurosPerUnit":"1","destination":"LOYALTY"}]}
                    """.formatted(session.sourceSha256()));
            JsonNode resolution = json.valueToTree(MigrationResolutionTemplateGenerator.legacyInventory().generate(source, session.sourceSha256()));
            for (JsonNode party : resolution.path("parties")) {
                ((tools.jackson.databind.node.ObjectNode) party).put("resolvedDocumentType", " otro ");
                ((tools.jackson.databind.node.ObjectNode) party).put("resolvedDocumentNumber", " " + party.path("sourceId").asText() + " ");
            }
            assertTrue(json.valueToTree(session.simulate(mapped, resolution)).path("accepted").asBoolean());
            var customer = (tools.jackson.databind.node.ObjectNode) resolution.path("parties").get(0);
            assertEquals("CUSTOMER", customer.path("kind").asText());
            customer.put("resolvedDocumentNumber", "DIFFERENT");
            var conflict = json.valueToTree(session.simulate(mapped, resolution));
            assertFalse(conflict.path("accepted").asBoolean());
            assertEquals(1, conflict.at("/counts/blocked").asLong());
            assertTrue(conflict.path("issues").toString().contains("MAPPING_RESOLUTION_CONFLICT"));
            JsonNode rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "cliente", "plan", mapped))));
            assertTrue(rows.at("/rows/0/issues").toString().contains("MAPPING_RESOLUTION_CONFLICT"));
            assertEquals("0001", rows.at("/rows/0/result/targetDocumentNumber").asText());
            customer.put("resolvedDocumentNumber", customer.path("sourceId").asText());
            customer.put("resolvedDocumentType", "NIF");
            assertFalse(json.valueToTree(session.simulate(mapped, resolution)).path("accepted").asBoolean());
            rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "cliente", "plan", mapped))));
            assertEquals("targetDocumentType", rows.at("/rows/0/issues/0/field").asText());
            customer.put("resolvedDocumentType", "OTRO");
            assertTrue(json.valueToTree(session.simulate(mapped, resolution)).path("accepted").asBoolean());
            rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "cliente", "plan", mapped))));
            assertFalse(rows.toString().contains("MAPPING_RESOLUTION_CONFLICT"));
        }
    }

    private JsonNode plan(String rules) { return json.readTree("{\"version\":1,\"sourceSha256\":\"" + "A".repeat(64) + "\",\"rules\":" + rules + "}"); }
}
