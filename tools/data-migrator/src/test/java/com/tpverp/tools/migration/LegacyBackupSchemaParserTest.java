package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import org.junit.jupiter.api.Test;

class LegacyBackupSchemaParserTest {

    @Test
    void parsesColumnsWithoutConfusingTypeAndConstraintCommas() {
        String createSql = """
                CREATE TABLE `sample` (
                  `id` bigint NOT NULL,
                  `kind` enum('first,part','second') NOT NULL,
                  `amount` decimal(12,2) DEFAULT NULL,
                  PRIMARY KEY (`id`),
                  KEY `idx_kind_amount` (`kind`,`amount`),
                  CONSTRAINT `chk_amount` CHECK (`amount` &gt;= 0)
                ) ENGINE=InnoDB
                """;
        LegacyBackupSchema schema = LegacyBackupSchemaParser.parse(xml("5", "SaMpLe", createSql));

        assertEquals("5", schema.databaseVersion());
        assertEquals(List.of("id", "kind", "amount"), schema.columns("SAMPLE"));
        assertEquals(List.of("amount", "id", "kind"), schema.physicalColumns("sample"));
    }

    @Test
    void parsesOneLineCreateStatements() {
        LegacyBackupSchema schema = LegacyBackupSchemaParser.parse(xml(
                "7",
                "sample",
                "CREATE TABLE sample (id bigint, value varchar(255), INDEX idx_value (value))"));

        assertEquals(List.of("id", "value"), schema.columns("sample"));
    }

    @Test
    void rejectsDocumentTypeDeclarations() {
        String xml = """
                <!DOCTYPE root [<!ENTITY external SYSTEM "file:///not-allowed">]>
                <Root><DBVersion>&external;</DBVersion></Root>
                """;

        assertThrows(IllegalArgumentException.class,
                () -> LegacyBackupSchemaParser.parse(xml.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void schemaDefensivelyCopiesTablesAndColumns() {
        var columns = new ArrayList<>(List.of("id"));
        var tables = new LinkedHashMap<String, List<String>>();
        tables.put("sample", columns);
        LegacyBackupSchema schema = new LegacyBackupSchema("1", tables);

        columns.add("later");
        tables.put("other", List.of("id"));

        assertEquals(List.of("id"), schema.columns("sample"));
        assertEquals(List.of("id"), schema.physicalColumns("SAMPLE"));
        assertEquals(List.of(), schema.columns("other"));
        assertThrows(UnsupportedOperationException.class, () -> schema.columns("sample").add("blocked"));
        assertThrows(UnsupportedOperationException.class,
                () -> schema.physicalColumns("sample").add("blocked"));
    }

    private static byte[] xml(String version, String table, String createSql) {
        String escapedSql = createSql
                .replace("&", "&amp;")
                .replace("\"", "&quot;")
                .replace("<", "&lt;")
                .replace(">", "&gt;")
                .replace("\r", "&#13;")
                .replace("\n", "&#10;");
        String xml = "<Root><DBVersion>" + version + "</DBVersion><Table Name=\"" + table
                + "\" CreateSQL=\"" + escapedSql + "\"/></Root>";
        return xml.getBytes(StandardCharsets.UTF_8);
    }
}
