package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class LegacyArchiveAnalyzerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void analyzesWithoutPersistingSourceNameOrRowValues() throws Exception {
        Path archive = temporaryDirectory.resolve("private-source-name.BHB");
        createArchive(archive, Map.of(
                "STRU.XML", schemaXml(),
                "MarketBackup.ini", metadata(),
                "sample.dat", "1,private-row-value\ncontinued\r\n2,other-private-value\r\n"));

        MigrationAnalysisReport report = new LegacyArchiveAnalyzer().analyze(archive);
        String json = JsonMapper.builder().build().writeValueAsString(report);

        assertEquals("Migración de datos", report.sourceLabel());
        assertEquals(3, report.archiveEntries());
        assertEquals(1, report.dataTables());
        assertEquals(1, report.nonEmptyTables());
        assertEquals(2, report.totalRows());
        assertEquals(0, report.malformedRows());
        assertEquals(0, report.blockingMalformedRows());
        assertEquals(0, report.tables().getFirst().reconstructedRows());
        assertEquals(Map.of(2, 2L), report.tables().getFirst().observedColumnCounts());
        assertEquals("3.30", report.metadata().get("Version.Application"));
        assertFalse(json.contains("private-source-name"));
        assertFalse(json.contains("private-row-value"));
        assertFalse(json.contains("other-private-value"));
        assertFalse(json.contains("Sensitive customer"));
    }

    @Test
    void rejectsInternalPathsThatCouldEscapeAnExtractionDirectory() throws Exception {
        Path archive = temporaryDirectory.resolve("invalid-copy.BHB");
        createArchive(archive, Map.of("../sample.dat", "1,value\r\n"));

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> new LegacyArchiveAnalyzer().analyze(archive));

        assertTrue(exception.getMessage().contains("ruta interna no permitida"));
    }

    @Test
    void reconstructsMultilineRecordsUsingTheSchemaColumnCount() throws Exception {
        Path archive = temporaryDirectory.resolve("multiline-copy.BHB");
        createArchive(archive, Map.of(
                "STRU.XML", schemaXml(4),
                "MarketBackup.ini", metadata(),
                "sample.dat", "a,b\r\ncontinued,c,d\r\n"));

        MigrationAnalysisReport report = new LegacyArchiveAnalyzer().analyze(archive);

        assertEquals(1, report.totalRows());
        assertEquals(0, report.malformedRows());
        assertEquals(0, report.blockingMalformedRows());
        assertEquals(1, report.tables().getFirst().reconstructedRows());
        assertEquals(Map.of(4, 1L), report.tables().getFirst().observedColumnCounts());
    }

    @Test
    void reportsVariableTechnicalRowsWithoutBlockingTheAnalysis() throws Exception {
        Path archive = temporaryDirectory.resolve("technical-copy.BHB");
        createArchive(archive, Map.of(
                "STRU.XML", schemaXml("opcion", 7),
                "MarketBackup.ini", metadata(),
                "opcion.dat", "a,b,c,d,e\r\nx,y,z\r\ncontinued\r\nmore\r\n"));

        MigrationAnalysisReport report = new LegacyArchiveAnalyzer().analyze(archive);

        assertEquals(4, report.totalRows());
        assertEquals(4, report.malformedRows());
        assertEquals(0, report.blockingMalformedRows());
        assertEquals(0, report.tables().getFirst().reconstructedRows());
        assertEquals(true, report.tables().getFirst().excludedFromMigration());
    }

    private static String schemaXml() {
        return schemaXml(2);
    }

    private static String schemaXml(int columns) {
        return schemaXml("sample", columns);
    }

    private static String schemaXml(String table, int columns) {
        StringBuilder createSql = new StringBuilder("CREATE TABLE ").append(table).append(" (");
        for (int index = 1; index <= columns; index++) {
            if (index > 1) {
                createSql.append(", ");
            }
            createSql.append("`column_").append(index).append("` longtext");
        }
        createSql.append(')');
        return "<Root><DBVersion>5</DBVersion><Table Name=\"" + table + "\" CreateSQL=\""
                + createSql + "\"/></Root>";
    }

    private static String metadata() {
        return """
                [Version]
                Version=5
                MySQL=5.7.36
                Owner=Sensitive customer
                ApplicationBuild=3.30
                [Backup]
                Dump=0
                BLOB_BASE64=1
                DateTime=2026-08-11 11:25:38
                """;
    }

    private static void createArchive(Path target, Map<String, String> entries) throws IOException {
        try (var output = new SevenZOutputFile(target.toFile())) {
            for (var item : entries.entrySet()) {
                byte[] contents = item.getValue().getBytes(StandardCharsets.UTF_8);
                var entry = new SevenZArchiveEntry();
                entry.setName(item.getKey());
                entry.setSize(contents.length);
                output.putArchiveEntry(entry);
                output.write(contents);
                output.closeArchiveEntry();
            }
        }
    }
}
