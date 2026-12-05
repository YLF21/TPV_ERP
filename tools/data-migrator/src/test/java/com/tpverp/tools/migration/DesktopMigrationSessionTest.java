package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

class DesktopMigrationSessionTest {
    @TempDir Path temporary;
    private final JsonMapper json = JsonMapper.builder().build();

    @Test void excludedHistoricalStockIsCountedButNeverIndexedAndRequiresAnActualStockSnapshot() throws Exception {
        for (int stockMode : new int[] {0, 1, 2}) {
            try (var session = new DesktopMigrationSession(json)) {
                var opened = json.valueToTree(session.open(stockHistoryFixture(stockMode)));
                assertEquals(4, opened.path("countedExcludedRows").asLong());
                assertEquals(stockMode == 2 ? 2 : 1, opened.path("totalRows").asLong());
                assertEquals(opened.path("totalRows").asLong() + 4, opened.path("scannedRows").asLong());
                assertFalse(opened.toString().contains("never-indexed"));
                for (String table : List.of("stockentrada", "stockentradaarticulo", "stockajuste", "stockajustearticulo")) {
                    var metadata = findTable(opened.path("tables"), table);
                    assertEquals("EXCLUDED", metadata.path("scopeStatus").asText());
                    assertEquals("WAREHOUSE_MOVEMENT", metadata.path("exclusionReason").asText());
                    assertTrue(metadata.path("rowCountKnown").asBoolean());
                    assertEquals(1, metadata.path("rowCount").asLong());
                    assertThrows(IllegalArgumentException.class, () -> session.dispatch("ROWS", json.valueToTree(Map.of("table", table))));
                }
                var simulation = json.valueToTree(session.simulate(plan(session, "[]"), null));
                assertEquals(stockMode == 2 ? 0 : 1, issueCount(simulation, "STOCK_SNAPSHOT_REQUIRES_VERIFICATION"));
                assertFalse(simulation.path("issues").toString().contains("UNMAPPED_TABLE_STOCKENTRADA"));
                assertFalse(simulation.path("issues").toString().contains("UNMAPPED_TABLE_STOCKAJUSTE"));
                if (stockMode == 2) assertDoesNotThrow(session::verifyStockSnapshot);
                else assertEquals("STOCK_SNAPSHOT_REQUIRES_VERIFICATION", assertThrows(IllegalArgumentException.class, session::verifyStockSnapshot).getMessage());
                var indexed = new java.util.ArrayList<String>();
                session.forEachRow(null, row -> indexed.add(row.sourceRowId()));
                assertTrue(indexed.stream().noneMatch(id -> id.startsWith("stockentrada:") || id.startsWith("stockentradaarticulo:") || id.startsWith("stockajuste:") || id.startsWith("stockajustearticulo:")));
            }
        }
    }

    private Path stockHistoryFixture(int stockMode) throws Exception {
        Path target = temporary.resolve("stock-history-" + stockMode + ".BHB");
        Map<String, String> rows = new LinkedHashMap<>();
        rows.put("articulo", "P1\r\n");
        for (String table : List.of("stockentrada", "stockentradaarticulo", "stockajuste", "stockajustearticulo")) rows.put(table, "never-indexed\r\n");
        if (stockMode != 0) rows.put("stock", stockMode == 1 ? "" : "0\r\n");
        StringBuilder schema = new StringBuilder("<Root><DBVersion>3.30</DBVersion>");
        rows.keySet().forEach(table -> schema.append("<Table Name=\"").append(table).append("\" CreateSQL=\"CREATE TABLE ")
                .append(table).append(" (").append(table.equals("articulo") ? "ArticuloID" : table.equals("stock") ? "stock" : "DocumentoNo").append(" varchar(40))\"/>"));
        schema.append("</Root>");
        Map<String, String> entries = new LinkedHashMap<>(); entries.put("STRU.XML", schema.toString());
        rows.forEach((table, data) -> entries.put(table + ".dat", data));
        try (var output = new SevenZOutputFile(target.toFile())) {
            for (var item : entries.entrySet()) {
                byte[] bytes = item.getValue().getBytes(StandardCharsets.UTF_8);
                var entry = new SevenZArchiveEntry(); entry.setName(item.getKey()); entry.setSize(bytes.length);
                output.putArchiveEntry(entry); output.write(bytes); output.closeArchiveEntry();
            }
        }
        return target;
    }

    @Test void matrixNeverClaimsUnmappedMastersWerePreservedByTheirRowHash() throws Exception {
        var product = MasterDataTestFixtures.product("1", "2", "0", "1");
        product.put("UnusedLegacy", "not-persisted"); product.put("UnrelatedID", "88"); product.put("Password", "secret");
        Path archive = temporary.resolve("field-matrix.BHB");
        MasterDataTestFixtures.createArchive(archive, Map.of("articulo", List.of(product),
                "stock", List.of(MasterDataTestFixtures.stock("1", "1", "4")),
                "ivatipo", List.of(MasterDataTestFixtures.vatType("1")),
                "vale", List.of(Map.of("DocumentoNo", "1", "DocumentoOrigenTipo", "Ticket", "Importe", "20")),
                "punto", List.of(Map.of("Saldo", "20", "ClienteID", "1")),
                "ticket", List.of(Map.of("DocumentoNo", "1", "Total", "10")),
                "opcion", List.of(Map.of("Setting", "excluded-value"))));
        try (var session = new DesktopMigrationSession(json)) {
            var tables = json.valueToTree(session.open(archive)).path("tables");
            assertEquals("AVAILABLE_TO_MAP", findColumn(tables, "articulo", "UnusedLegacy").path("disposition").asText());
            assertEquals("AVAILABLE_TO_MAP", findColumn(tables, "articulo", "UnrelatedID").path("disposition").asText());
            assertEquals("IDENTITY_REFERENCE", findColumn(tables, "articulo", "ArticuloID").path("disposition").asText());
            assertEquals("EXCLUDED", findColumn(tables, "articulo", "Password").path("disposition").asText());
            assertEquals("SOURCE_ONLY", findColumn(tables, "vale", "DocumentoOrigenTipo").path("disposition").asText());
            assertEquals("AVAILABLE_TO_MAP", findColumn(tables, "punto", "Saldo").path("disposition").asText());
            assertEquals("OPERATIONAL_CONVERSION", findColumn(tables, "stock", "stock").path("disposition").asText());
            assertEquals("existencia.cantidad", findColumn(tables, "stock", "stock").path("targetFields").get(0).asText());
            assertEquals("impuesto_tienda.porcentaje", findColumn(tables, "ivatipo", "IVA").path("targetFields").get(0).asText());
            assertEquals("PRESERVED_ORIGINAL", findColumn(tables, "ticket", "Total").path("disposition").asText());
            assertEquals("EXCLUDED", findColumn(tables, "opcion", "Setting").path("disposition").asText());
            assertFalse(tables.toString().contains("not-persisted"));
            assertFalse(tables.toString().contains("excluded-value"));
        }
    }

    private static JsonNode findColumn(JsonNode tables, String table, String column) {
        for (JsonNode entry : findTable(tables, table).path("columns")) if (entry.path("name").asText().equals(column)) return entry;
        fail("Missing column " + table + "." + column); return null;
    }

    @Test void metadataHasEveryFieldAndSimulationEvidenceNavigatesExactRows() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            JsonNode opened = json.valueToTree(session.open(fixture()));
            assertEquals("3.30", opened.path("sourceSchemaVersion").asText());
            for (JsonNode table : opened.path("tables")) {
                assertFalse(table.path("scopeStatus").asText().isBlank());
                assertFalse(table.path("scopeReason").asText().isBlank());
                for (JsonNode column : table.path("columns")) {
                    assertFalse(column.path("disposition").asText().isBlank());
                    assertTrue(column.path("targetFields").isArray());
                }
            }
            assertFalse(opened.path("tables").toString().contains("hidden-secret"));
            JsonNode plan = plan(session, "[]");
            JsonNode simulation = json.valueToTree(session.simulate(plan, null));
            JsonNode collision = null;
            for (JsonNode issue : simulation.path("issues")) if (issue.path("code").asText().equals("PRODUCT_IDENTIFIER_COLLISION")) collision = issue;
            assertNotNull(collision);
            assertFalse(collision.path("locations").isEmpty());
            JsonNode location = collision.path("locations").get(0);
            JsonNode page = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", location.path("table").asText(),
                    "sourceRowId", location.path("sourceRowId").asText(), "plan", plan))));
            assertEquals(1, page.path("total").asInt());
            assertEquals(location.path("sourceRowId"), page.at("/rows/0/sourceRowId"));
            assertThrows(IllegalArgumentException.class, () -> session.dispatch("ROWS", json.readTree("{\"table\":\"articulo\",\"sourceRowId\":\"cliente:1\"}")));
            assertEquals(simulation.path("simulationSha256"), json.valueToTree(session.simulate(plan, null)).path("simulationSha256"));
        }
    }

    @Test void ruleImpactsSeparateMatchingFromChangingWithoutDisclosingPartyValues() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(fixture());
            JsonNode plan = plan(session, """
                    [{"id":"keep","type":"PRODUCT_IDENTIFIER","table":"articulo","mode":"KEEP"},
                     {"id":"no-match","type":"PRODUCT_IDENTIFIER","table":"articulo","mode":"SWAP","selection":{"rowIds":["articulo:99"]}}]
                    """);
            JsonNode simulation = json.valueToTree(session.simulate(plan, null));
            assertEquals(2, simulation.at("/ruleImpacts/0/matchedRows").asLong());
            assertEquals(0, simulation.at("/ruleImpacts/0/changedRows").asLong());
            assertEquals(0, simulation.at("/ruleImpacts/1/matchedRows").asLong());
            assertFalse(simulation.at("/ruleImpacts/0").has("example"));
        }
    }

    @Test void indexesOncePagesSafelyAndPreservesLeadingZerosAcrossIdentifierSwap() throws Exception {
        Path archive = fixture();
        try (var session = new DesktopMigrationSession(json)) {
            JsonNode opened = json.valueToTree(session.open(archive));
            assertEquals(4, opened.path("tableCount").asInt());
            assertEquals(5, opened.path("totalRows").asInt());
            assertEquals(5, session.sourceAnalysis().totalRows());
            JsonNode plan = plan(session, """
                    [{"id":"swap","type":"PRODUCT_IDENTIFIER","table":"articulo","mode":"SWAP"}]
                    """);
            JsonNode response = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "articulo", "size", 1, "page", 1, "plan", plan))));
            assertEquals(2, response.path("total").asInt());
            assertEquals("articulo:2", response.at("/rows/0/sourceRowId").asText());
            assertEquals("00002", response.at("/rows/0/source/ArticuloID").asText());
            assertEquals("00999", response.at("/rows/0/result/targetCode").asText());
            assertEquals("00002", response.at("/rows/0/result/targetBarcode").asText());
            assertEquals("[REDACTED]", response.at("/rows/0/source/Password").asText());
            JsonNode search = json.valueToTree(session.dispatch("ROWS", json.readTree("{\"table\":\"articulo\",\"query\":\"hidden-secret\"}")));
            assertEquals(0, search.path("total").asInt());
            assertThrows(IllegalArgumentException.class, () -> session.dispatch("ROWS", json.readTree("{\"table\":\"opcion\"}")));
            assertThrows(IllegalArgumentException.class, () -> session.dispatch("ROWS", json.readTree("{\"table\":\"articulo\",\"sortBy\":\"x; DROP TABLE source_0\"}")));
            java.nio.file.Files.delete(archive);
            assertEquals(2, json.valueToTree(session.dispatch("ROWS", json.readTree("{\"table\":\"articulo\"}"))).path("total").asInt());
            assertEquals(opened.path("sourceSha256").asText(), session.sourceSha256());
        }
    }

    @Test void explicitExclusionsAreVisibleButNotIndexedAndUnknownTablesStillBlock() throws Exception {
        Path archive = temporary.resolve("scope.BHB");
        MasterDataTestFixtures.createArchive(archive, Map.of(
                "articuloclase", List.of(Map.of("ClaseID", "1")),
                "stock", List.of(Map.of("ArticuloID", "1", "stock", "3")),
                "stockextra", List.of(Map.of("ArticuloID", "1", "stock", "9")),
                "ticketcobro", List.of(Map.of("DocumentoNo", "1", "Cobro", "4")),
                "abono", List.of(Map.of("DocumentoNo", "2")),
                "unexpectedticketfuture", List.of(Map.of("DocumentoNo", "3"))));
        try (var session = new DesktopMigrationSession(json)) {
            JsonNode opened = json.valueToTree(session.open(archive));
            assertEquals(3, opened.path("totalRows").asInt());
            JsonNode tables = opened.path("tables");
            assertEquals("EXCLUDED", findTable(tables, "ticketcobro").path("status").asText());
            assertEquals("SEPARATE_TICKET_PAYMENT", findTable(tables, "ticketcobro").path("exclusionReason").asText());
            assertFalse(findTable(tables, "ticketcobro").path("rowCountKnown").asBoolean());
            assertEquals("AUXILIARY_STOCK", findTable(tables, "stockextra").path("exclusionReason").asText());
            assertEquals("AVAILABLE", findTable(tables, "articuloclase").path("status").asText());
            assertThrows(IllegalArgumentException.class, () -> session.dispatch("ROWS", json.readTree("{\"table\":\"ticketcobro\"}")));
            JsonNode simulation = json.valueToTree(session.simulate(plan(session, "[]"), null));
            assertTrue(simulation.path("issues").toString().contains("SOURCE_TABLE_UNREVIEWED_UNEXPECTEDTICKETFUTURE"));
            assertFalse(simulation.path("issues").toString().contains("UNMAPPED_TABLE_TICKETCOBRO"));
            assertFalse(simulation.path("issues").toString().contains("UNMAPPED_TABLE_STOCKEXTRA"));
            assertFalse(simulation.path("issues").toString().contains("HISTORY_TICKET_WITHOUT_PAYMENT"));
        }
    }

    @Test void unsupportedSourceSchemaVersionBlocksEvenWhenKnownTablesArePresent() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(fixture("3.31"));
            JsonNode simulation = json.valueToTree(session.simulate(plan(session, "[]"), null));
            assertFalse(simulation.path("accepted").asBoolean());
            assertTrue(simulation.path("issues").toString().contains("SOURCE_SCHEMA_VERSION_UNSUPPORTED"));
        }
    }

    @Test void schemaOnlyTechnicalTablesAreKnownButAnUnknownSchemaOnlyTableCannotBeOpened() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            JsonNode opened = json.valueToTree(session.open(schemaOnlyFixture("impresoraservidor", "ordenadorejecutando")));
            assertEquals(3, opened.path("tableCount").asInt());
            assertEquals(1, opened.path("totalRows").asInt());
            assertEquals("EXCLUDED", findTable(opened.path("tables"), "impresoraservidor").path("status").asText());
            assertEquals("EXCLUDED", findTable(opened.path("tables"), "ordenadorejecutando").path("status").asText());
            assertFalse(findTable(opened.path("tables"), "impresoraservidor").path("rowCountKnown").asBoolean());
        }
        try (var session = new DesktopMigrationSession(json)) {
            assertThrows(IllegalArgumentException.class, () -> session.open(schemaOnlyFixture("unreviewed_schema_table")));
        }
    }

    private static JsonNode findTable(JsonNode tables, String name) {
        for (JsonNode table : tables) if (name.equals(table.path("name").asText())) return table;
        fail("Missing table: " + name);
        return null;
    }

    @Test void configurablePointsRatioUsesExactMoneyAndNoExpiryByDefault() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(fixture());
            JsonNode plan = plan(session, """
                    [{"id":"balance","type":"POINTS_TO_LOYALTY","table":"punto","pointsField":"Saldo","customerField":"ClienteID","pointsPerUnit":"20","eurosPerUnit":"1","destination":"LOYALTY"}]
                    """);
            JsonNode page = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "punto", "plan", plan))));
            assertEquals("1.05", page.at("/rows/0/result/targetLoyaltyBalance").asText());
            assertTrue(page.at("/rows/0/result/targetLoyaltyExpiry").isNull());
            assertEquals("0", page.at("/rows/0/result/targetLoyaltyPointsRemaining").asText());
            JsonNode changedRatio = plan(session, """
                    [{"id":"balance","type":"POINTS_TO_LOYALTY","table":"punto","pointsField":"Saldo","customerField":"ClienteID","pointsPerUnit":"10","eurosPerUnit":"1","destination":"LOYALTY"}]
                    """);
            JsonNode second = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "punto", "plan", changedRatio))));
            assertEquals("2.10", second.at("/rows/0/result/targetLoyaltyBalance").asText());
            assertNotEquals(session.planSha256(plan), session.planSha256(changedRatio));
            JsonNode fraction = plan(session, """
                    [{"id":"balance","type":"POINTS_TO_LOYALTY","table":"punto","pointsField":"Saldo","customerField":"ClienteID","pointsPerUnit":"200","eurosPerUnit":"1","destination":"LOYALTY"}]
                    """);
            JsonNode blocked = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "punto", "plan", fraction))));
            assertEquals("DECIMAL_PRECISION_REQUIRES_DECISION", blocked.at("/rows/0/issues/0/code").asText());
            ((tools.jackson.databind.node.ObjectNode) fraction.path("rules").get(0)).put("rounding", "HALF_UP");
            JsonNode rounded = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "punto", "plan", fraction))));
            assertEquals("0.11", rounded.at("/rows/0/result/targetLoyaltyBalance").asText());
            ((tools.jackson.databind.node.ObjectNode) fraction.path("rules").get(0)).put("rounding", "DOWN");
            JsonNode down = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "punto", "plan", fraction))));
            assertEquals("0.10", down.at("/rows/0/result/targetLoyaltyBalance").asText());
        }
    }

    @Test void blocksCrossFieldIdentifierCollisionsAndHistoricalRules() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(fixture());
            JsonNode empty = plan(session, "[]");
            JsonNode simulation = json.valueToTree(session.simulate(empty, null));
            assertFalse(simulation.path("ready").asBoolean());
            assertTrue(simulation.path("issues").toString().contains("PRODUCT_IDENTIFIER_COLLISION"));
            JsonNode global = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "articulo", "plan", empty))));
            assertTrue(global.at("/rows/0/issues").toString().contains("PRODUCT_IDENTIFIER_COLLISION"));
            JsonNode wrong = plan(session, "[{\"id\":\"h\",\"type\":\"FIELD_MAPPING\",\"table\":\"ticket\",\"sourceField\":\"Total\",\"targetField\":\"targetRetailPrice\"}]");
            assertThrows(IllegalArgumentException.class, () -> session.planSha256(wrong));
            assertThrows(IllegalArgumentException.class, () -> session.planSha256(json.readTree("{\"version\":1,\"sourceSha256\":\"wrong\",\"rules\":[]}")));
        }
    }

    @Test void precisionConversionIsExplicitAndCannotChangeUnsupportedDestinationFields() throws Exception {
        var engine = new DesktopMigrationTransform();
        Map<String, String> source = Map.of("ArticuloID", "001", "CodigoBarra", "009", "PrecioDetalle", "1.2345");
        JsonNode plan = json.readTree("""
                {"version":1,"sourceSha256":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","rules":[
                  {"id":"round","table":"articulo","type":"DECIMAL_ROUNDING","fields":["PrecioDetalle"],"scale":3,"rounding":"HALF_UP"},
                  {"id":"price","table":"articulo","type":"FIELD_MAPPING","sourceField":"PrecioDetalle","targetField":"targetRetailPrice"}
                ]}
                """);
        var schema = Map.of("articulo", List.of("ArticuloID", "CodigoBarra", "PrecioDetalle"));
        engine.validatePlan(plan, "A".repeat(64), schema);
        var preview = engine.apply("articulo", "articulo:1", source, plan);
        assertEquals("1.235", preview.result().get("targetRetailPrice"));
        assertEquals("1.2345", preview.source().get("PrecioDetalle"));
        assertTrue(preview.issues().isEmpty());
        ((tools.jackson.databind.node.ObjectNode) plan.path("rules").get(1)).put("targetField", "targetWarehouseId");
        assertThrows(IllegalArgumentException.class, () -> engine.validatePlan(plan, "A".repeat(64), schema));
    }

    @Test void validatesRuleSelectionsAndRejectsOverlappingWrites() throws Exception {
        try (var session = new DesktopMigrationSession(json)) {
            session.open(fixture());
            JsonNode plan = plan(session, """
                    [{"id":"a","type":"PRODUCT_IDENTIFIER","table":"articulo","mode":"SWAP","selection":{"rowIds":["articulo:1"]}},
                     {"id":"b","type":"PRODUCT_IDENTIFIER","table":"articulo","mode":"KEEP","selection":{"query":"First"}}]
                    """);
            JsonNode rows = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "articulo", "plan", plan))));
            assertTrue(rows.at("/rows/0/issues").toString().contains("OVERLAPPING_RULES"));
            assertEquals("00002", rows.at("/rows/1/result/targetCode").asText());
            long[] count = {0}; session.forEachTable("articulo", null, row -> count[0]++); assertEquals(2, count[0]);
        }
    }

    @Test void resultingFiscalDocumentsUseCustomerNormalizationAndSupplierTypeSpecificKeys() throws Exception {
        Path archive = temporary.resolve("party-keys.BHB");
        var tables = new LinkedHashMap<String, List<Map<String, String>>>();
        tables.put("cliente", List.of(Map.of("EmpresaID", "C1", "CIF", "ORIGINAL-C1"), Map.of("EmpresaID", "C2", "CIF", "ORIGINAL-C2")));
        tables.put("proveedor", List.of(Map.of("EmpresaID", "S1", "CIF", "ORIGINAL-S1"), Map.of("EmpresaID", "S2", "CIF", "ORIGINAL-S2"),
                Map.of("EmpresaID", "S3", "CIF", "ORIGINAL-S3"), Map.of("EmpresaID", "S4", "CIF", "ORIGINAL-S4"), Map.of("EmpresaID", "S5", "CIF", "ORIGINAL-S5")));
        MasterDataTestFixtures.createArchive(archive, tables);
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive);
            JsonNode plan = plan(session, """
                    [{"id":"ct","type":"FIELD_MAPPING","table":"cliente","sourceField":"EmpresaID","targetField":"targetDocumentType","mapping":{"C1":"NIF","C2":"CIF"}},
                     {"id":"cn","type":"FIELD_MAPPING","table":"cliente","sourceField":"EmpresaID","targetField":"targetDocumentNumber","mapping":{"C1":" A- 1 ","C2":"a1"}},
                     {"id":"st","type":"FIELD_MAPPING","table":"proveedor","sourceField":"EmpresaID","targetField":"targetDocumentType","mapping":{"S1":"NIF","S2":"NIF","S3":"NIF","S4":"CIF","S5":"CIF"}},
                     {"id":"sn","type":"FIELD_MAPPING","table":"proveedor","sourceField":"EmpresaID","targetField":"targetDocumentNumber","mapping":{"S1":" A- 1 ","S2":"a1","S3":"SHARED","S4":"shared","S5":" SHARED "}}]
                    """);
            JsonNode simulated = json.valueToTree(session.simulate(plan, null));
            assertEquals(2, issueCount(simulated, "CUSTOMER_DOCUMENT_COLLISION"));
            assertEquals(2, issueCount(simulated, "SUPPLIER_DOCUMENT_COLLISION"));
            // Pending fiscal values are accepted; actual collisions remain blocked.
            assertEquals(0, issueCount(simulated, "FISCAL_DOCUMENT_INVALID"));
            assertEquals(4, simulated.at("/counts/blocked").asLong());
            JsonNode customers = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "cliente", "plan", plan))));
            assertTrue(customers.at("/rows/0/issues").toString().contains("CUSTOMER_DOCUMENT_COLLISION"));
            JsonNode suppliers = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "proveedor", "plan", plan))));
            assertTrue(suppliers.at("/rows/0/issues").isEmpty());
            assertTrue(suppliers.at("/rows/1/issues").isEmpty());
            assertTrue(suppliers.at("/rows/2/issues").isEmpty());
            assertTrue(suppliers.at("/rows/3/issues").toString().contains("SUPPLIER_DOCUMENT_COLLISION"));
        }
        assertEquals("AB12", DesktopMigrationSession.customerDocumentKey("\t a-b 12\r\n"));
        assertEquals("A\tB", DesktopMigrationSession.customerDocumentKey("a\tb"));
        assertEquals("A\u00a0B", DesktopMigrationSession.customerDocumentKey("a\u00a0b"));
    }

    @Test void sourceFractionalPointsAreBlockedEvenWhenEuroRoundingIsExplicit() throws Exception {
        Path archive = temporary.resolve("fractional-points.BHB");
        MasterDataTestFixtures.createArchive(archive, Map.of("punto", List.of(
                Map.of("ClienteID", "C1", "Saldo", "1.5"), Map.of("ClienteID", "C2", "Saldo", "9223372036854775808"),
                Map.of("ClienteID", "C3", "Saldo", "21.0000"))));
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive);
            JsonNode plan = plan(session, """
                    [{"id":"balance","type":"POINTS_TO_LOYALTY","table":"punto","pointsField":"Saldo","customerField":"ClienteID","pointsPerUnit":"20","eurosPerUnit":"1","destination":"LOYALTY","rounding":"HALF_UP"}]
                    """);
            JsonNode page = json.valueToTree(session.dispatch("ROWS", json.valueToTree(Map.of("table", "punto", "plan", plan))));
            assertEquals("POINTS_SOURCE_INTEGER_REQUIRED", page.at("/rows/0/issues/0/code").asText());
            assertFalse(page.at("/rows/0/result").has("targetLoyaltyBalance"));
            assertEquals("POINTS_SOURCE_OUT_OF_RANGE", page.at("/rows/1/issues/0/code").asText());
            assertEquals("1.05", page.at("/rows/2/result/targetLoyaltyBalance").asText());
            JsonNode simulation = json.valueToTree(session.simulate(plan, null));
            assertFalse(simulation.path("accepted").asBoolean());
            assertEquals(1, issueCount(simulation, "POINTS_SOURCE_INTEGER_REQUIRED"));
            assertEquals(1, issueCount(simulation, "POINTS_SOURCE_OUT_OF_RANGE"));
            assertEquals("1.05", simulation.path("loyaltyTotal").asText());
        }
    }

    @Test void fiscalDeduplicationIncludesTheNormalizedTechnicianResolution() throws Exception {
        Path archive = temporary.resolve("resolved-party-collision.BHB");
        var customerOne = MasterDataTestFixtures.customer("C1"); customerOne.put("CIF", ""); customerOne.put("NumeroIVA", "");
        var customerTwo = MasterDataTestFixtures.customer("C2"); customerTwo.put("CIF", "A 1");
        var supplier = MasterDataTestFixtures.supplier("S1"); supplier.put("CIF", "SUPPLIER");
        var tables = new LinkedHashMap<String, List<Map<String, String>>>();
        tables.put("cliente", List.of(customerOne, customerTwo)); tables.put("proveedor", List.of(supplier));
        tables.put("articulo", List.of(MasterDataTestFixtures.product("P1", "UNIQUE", "S1", "10")));
        var voucher = new LinkedHashMap<String, String>();
        voucher.put("DocumentoNo", "1"); voucher.put("Importe", "5.0000"); voucher.put("Usado", "0"); voucher.put("Caducado", "0");
        voucher.put("Localizador", "UNIQUE-VOUCHER"); voucher.put("Fecha", "2026-09-22"); voucher.put("DocumentoOrigenTipo", "Ticket"); voucher.put("DocumentoOrigenNo", "1");
        tables.put("vale", List.of(voucher)); MasterDataTestFixtures.createArchive(archive, tables);
        try (var session = new DesktopMigrationSession(json)) {
            session.open(archive);
            JsonNode plan = plan(session, """
                    [{"id":"ct","type":"FIELD_MAPPING","table":"cliente","constantValue":"NIF","targetField":"targetDocumentType"},
                     {"id":"st","type":"FIELD_MAPPING","table":"proveedor","constantValue":"CIF","targetField":"targetDocumentType"}]
                    """);
            JsonNode resolution = json.valueToTree(MigrationResolutionTemplateGenerator.legacyInventory().generate(archive, session.sourceSha256())); assertEquals(1, resolution.path("parties").size());
            JsonNode incomplete = json.valueToTree(session.simulate(plan, resolution));
            assertFalse(incomplete.path("accepted").asBoolean());
            assertEquals(0, incomplete.path("pendingResolutions").asLong());
            assertTrue(incomplete.path("issues").toString().contains("RESOLUTION_VALUE_REQUIRED"));
            assertFalse(incomplete.path("issues").toString().contains("TECHNICIAN_RESOLUTIONS_REQUIRED"));
            assertThrows(IllegalArgumentException.class, () -> session.validatedResolution(resolution));
            var party = (tools.jackson.databind.node.ObjectNode) resolution.path("parties").get(0);
            party.put("resolvedDocumentType", "nif"); party.put("resolvedDocumentNumber", " a-1 ");
            assertEquals("A-1", session.validatedResolution(resolution).parties().getFirst().resolvedDocumentNumber());
            JsonNode simulation = json.valueToTree(session.simulate(plan, resolution));
            assertEquals(2, issueCount(simulation, "CUSTOMER_DOCUMENT_COLLISION"));
            assertEquals(0, simulation.path("pendingResolutions").asLong());
            assertFalse(simulation.path("accepted").asBoolean());
        }
    }

    @Test void activeOffersRequireExplicitModeStartAndValidDates() {
        var engine = new DesktopMigrationTransform();
        Map<String, String> source = Map.of("ArticuloID", "001", "CodigoBarra", "009", "Oferta", "1", "PrecioOferta", "4.0000");
        var none = engine.apply("articulo", "articulo:1", source, null);
        assertTrue(none.issues().stream().anyMatch(issue -> issue.code().equals("PRODUCT_OFFER_CONFIGURATION_REQUIRED")));
        JsonNode plan = json.readTree("""
                {"version":1,"sourceSha256":"AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA","rules":[
                  {"id":"offer","table":"articulo","type":"FIELD_MAPPING","constantValue":"OFFER_PRICE","targetField":"targetPriceUseMode"},
                  {"id":"start","table":"articulo","type":"FIELD_MAPPING","constantValue":"2026-09-22","targetField":"targetOfferStartsOn"},
                  {"id":"end","table":"articulo","type":"FIELD_MAPPING","constantValue":"2026-09-30","targetField":"targetOfferEndsOn"}
                ]}
                """);
        engine.validatePlan(plan, "A".repeat(64), Map.of("articulo", List.of("ArticuloID", "CodigoBarra", "Oferta", "PrecioOferta")));
        assertTrue(engine.apply("articulo", "articulo:1", source, plan).issues().isEmpty());
        Map<String, String> zeroOffer = new LinkedHashMap<>(source); zeroOffer.put("PrecioOferta", "0.0000");
        assertTrue(engine.apply("articulo", "articulo:1", zeroOffer, plan).issues().stream().anyMatch(issue -> issue.code().equals("PRODUCT_OFFER_PRICE_INVALID")));
        ((tools.jackson.databind.node.ObjectNode) plan.path("rules").get(2)).put("constantValue", "2026-09-21");
        assertTrue(engine.apply("articulo", "articulo:1", source, plan).issues().stream().anyMatch(issue -> issue.code().equals("PRODUCT_OFFER_DATES_INVALID")));
        ((tools.jackson.databind.node.ObjectNode) plan.path("rules").get(0)).put("constantValue", "NORMAL");
        assertTrue(engine.apply("articulo", "articulo:1", source, plan).issues().stream().anyMatch(issue -> issue.code().equals("PRODUCT_OFFER_FIELDS_WITH_NORMAL_MODE")));
        ((tools.jackson.databind.node.ArrayNode) plan.path("rules")).remove(2); ((tools.jackson.databind.node.ArrayNode) plan.path("rules")).remove(1);
        assertTrue(engine.apply("articulo", "articulo:1", source, plan).issues().isEmpty());
    }

    private static long issueCount(JsonNode simulation, String code) {
        for (JsonNode issue : simulation.path("issues")) if (code.equals(issue.path("code").asText())) return issue.path("count").asLong();
        return 0;
    }

    private JsonNode plan(DesktopMigrationSession session, String rules) { return json.readTree("{\"version\":1,\"sourceSha256\":\"" + session.sourceSha256() + "\",\"rules\":" + rules + "}"); }
    private Path fixture() throws Exception { return fixture("3.30"); }
    private Path schemaOnlyFixture(String... extraTables) throws Exception {
        Path target = temporary.resolve("schema-only-" + java.util.UUID.randomUUID() + ".BHB");
        var schema = new StringBuilder("<Root><DBVersion>3.30</DBVersion><Table Name=\"articulo\" CreateSQL=\"CREATE TABLE articulo (ArticuloID varchar(20))\"/>");
        for (String name : extraTables) schema.append("<Table Name=\"").append(name)
                .append("\" CreateSQL=\"CREATE TABLE ").append(name).append(" (ID varchar(20))\"/>");
        schema.append("</Root>");
        Map<String, String> entries = Map.of("STRU.XML", schema.toString(), "articulo.dat", "P1\r\n");
        try (var output = new SevenZOutputFile(target.toFile())) {
            for (var entryData : entries.entrySet()) {
                byte[] bytes = entryData.getValue().getBytes(StandardCharsets.UTF_8);
                var entry = new SevenZArchiveEntry(); entry.setName(entryData.getKey()); entry.setSize(bytes.length);
                output.putArchiveEntry(entry); output.write(bytes); output.closeArchiveEntry();
            }
        }
        return target;
    }
    private Path fixture(String sourceVersion) throws Exception {
        Path target = temporary.resolve("copy-" + java.util.UUID.randomUUID() + ".BHB");
        Map<String, String> entries = new LinkedHashMap<>();
        entries.put("STRU.XML", """
                <Root><DBVersion>3.30</DBVersion>
                <Table Name="articulo" CreateSQL="CREATE TABLE articulo (ArticuloID varchar(20), CodigoBarra varchar(20), NombreES varchar(100), Password varchar(100), PrecioDetalle decimal(14,4))"/>
                <Table Name="punto" CreateSQL="CREATE TABLE punto (ClienteID varchar(20), Saldo decimal(14,4))"/>
                <Table Name="ticket" CreateSQL="CREATE TABLE ticket (DocumentoNo varchar(20), Total decimal(14,4))"/>
                <Table Name="opcion" CreateSQL="CREATE TABLE opcion (Clave varchar(20), Valor varchar(100))"/>
                </Root>
                """.replace("<DBVersion>3.30</DBVersion>", "<DBVersion>" + sourceVersion + "</DBVersion>"));
        entries.put("articulo.dat", "00001,00002,First,hidden-secret,10.0000\r\n00002,00999,Second,hidden-secret,12.0000\r\n");
        entries.put("punto.dat", "C1,21\r\nC2,40\r\n");
        entries.put("ticket.dat", "T1,10.00\r\n");
        entries.put("opcion.dat", "anything,credentials,variable,row\r\n");
        try (var output = new SevenZOutputFile(target.toFile())) {
            for (var pair : entries.entrySet()) {
                byte[] bytes = pair.getValue().getBytes(StandardCharsets.UTF_8); var entry = new SevenZArchiveEntry();
                entry.setName(pair.getKey()); entry.setSize(bytes.length); output.putArchiveEntry(entry); output.write(bytes); output.closeArchiveEntry();
            }
        }
        return target;
    }
}
