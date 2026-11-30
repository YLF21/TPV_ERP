package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MasterDataDryRunAnalyzerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void reportsOnlyAggregateCountsAndSafeFindingCodes() throws Exception {
        Path archive = temporaryDirectory.resolve("private-source-file.BHB");
        var tables = new LinkedHashMap<String, List<Map<String, String>>>();
        tables.put("ivatipo", List.of(
                MasterDataTestFixtures.vatType("01"),
                MasterDataTestFixtures.vatType("02")));
        tables.put("almacen", List.of(MasterDataTestFixtures.warehouse("01")));
        tables.put("articuloclase", List.of(
                MasterDataTestFixtures.category("10", "01"),
                MasterDataTestFixtures.category("20", "99"),
                MasterDataTestFixtures.category("30", "")));
        tables.put("cliente", List.of(MasterDataTestFixtures.customer("0001")));
        tables.put("proveedor", List.of(MasterDataTestFixtures.supplier("0007")));
        tables.put("articulo", List.of(
                MasterDataTestFixtures.product("000001", "private-duplicate-value", "0007", "10"),
                MasterDataTestFixtures.product("000002", "private-duplicate-value", "0007", "10"),
                MasterDataTestFixtures.product("000003", "", "0999", "99"),
                MasterDataTestFixtures.product("000004", "", "", ""),
                MasterDataTestFixtures.product("000005", "", "0", "10")));
        tables.put("stock", List.of(
                MasterDataTestFixtures.stock("01", "000001", "-1.0000"),
                MasterDataTestFixtures.stock("01", "private-missing-product", "0.0000"),
                MasterDataTestFixtures.stock("01", "000002", "2.0000")));
        MasterDataTestFixtures.createArchive(archive, tables);

        MasterDataDryRunReport report = new MasterDataDryRunAnalyzer().analyze(archive);

        assertEquals(2, report.rowCount(MasterDataEntityCode.TAX_TYPE));
        assertEquals(1, report.rowCount(MasterDataEntityCode.WAREHOUSE));
        assertEquals(3, report.rowCount(MasterDataEntityCode.PRODUCT_CATEGORY));
        assertEquals(1, report.rowCount(MasterDataEntityCode.CUSTOMER));
        assertEquals(1, report.rowCount(MasterDataEntityCode.SUPPLIER));
        assertEquals(5, report.rowCount(MasterDataEntityCode.PRODUCT));
        assertEquals(3, report.rowCount(MasterDataEntityCode.STOCK));
        assertEquals(1, report.findingCount(MasterDataFindingCode.DUPLICATE_BARCODE_VALUE));
        assertEquals(1, report.findingCount(MasterDataFindingCode.STOCK_PRODUCT_NOT_FOUND));
        assertEquals(1, report.findingCount(MasterDataFindingCode.STOCK_NEGATIVE));
        assertEquals(1, report.findingCount(MasterDataFindingCode.STOCK_ZERO));
        assertEquals(1, report.findingCount(MasterDataFindingCode.STOCK_POSITIVE));
        assertEquals(1, report.findingCount(MasterDataFindingCode.PRODUCT_SUPPLIER_MISSING));
        assertEquals(1, report.findingCount(MasterDataFindingCode.PRODUCT_CATEGORY_MISSING));
        assertEquals(1, report.findingCount(MasterDataFindingCode.PRODUCT_CATEGORY_TAX_MISSING));
        assertEquals(1, report.findingCount(
                MasterDataFindingCode.CUSTOMER_FISCAL_IDENTIFIER_MISSING));
        assertEquals(1, report.findingCount(
                MasterDataFindingCode.SUPPLIER_FISCAL_IDENTIFIER_MISSING));
        assertEquals(1, report.findingCount(
                MasterDataFindingCode.PRODUCT_SHARED_BARCODE_OMITTED_GROUP));
        assertEquals(2, report.findingCount(
                MasterDataFindingCode.PRODUCT_SHARED_BARCODE_OMITTED_PRODUCT));
        assertEquals(0, report.findingCount(
                MasterDataFindingCode.PRODUCT_IDENTIFIER_COLLISION_GROUP));
        assertEquals(0, report.findingCount(
                MasterDataFindingCode.PRODUCT_IDENTIFIER_COLLISION_PRODUCT));

        String rendered = report.toString();
        assertFalse(rendered.contains("private-source-file"));
        assertFalse(rendered.contains("private-duplicate-value"));
        assertFalse(rendered.contains("private-missing-product"));
    }

    @Test
    void blocksPrimaryAndCrossCollisionsWithoutTreatingThemAsSharedSecondaryWarnings() {
        var rows = List.of(
                MasterDataTestFixtures.product("A", "SECONDARY", "7", "10"),
                MasterDataTestFixtures.product("a", "SECONDARY", "7", "10"),
                MasterDataTestFixtures.product("D", "SECONDARY", "7", "10"),
                MasterDataTestFixtures.product("B", "A", "7", "10"),
                MasterDataTestFixtures.product("C", "CROSS", "7", "10"),
                MasterDataTestFixtures.product("CROSS", "OTHER", "7", "10"));
        MasterDataDryRunReport report = new MasterDataDryRunAnalyzer().analyzeRows(
                accept -> rows.forEach(row -> accept.accept(
                        MasterDataTestFixtures.row("articulo", row))));

        assertEquals(0, report.findingCount(
                MasterDataFindingCode.PRODUCT_SHARED_BARCODE_OMITTED_GROUP));
        assertEquals(0, report.findingCount(
                MasterDataFindingCode.PRODUCT_SHARED_BARCODE_OMITTED_PRODUCT));
        assertEquals(2, report.findingCount(
                MasterDataFindingCode.PRODUCT_IDENTIFIER_COLLISION_GROUP));
        assertEquals(5, report.findingCount(
                MasterDataFindingCode.PRODUCT_IDENTIFIER_COLLISION_PRODUCT));
    }
}
