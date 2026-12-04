package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;

/** Opt-in aggregate check against the independently counted V309 source archive. */
class LegacyPhysicalLineNormalizerSourceTest {

    @Test
    @EnabledIfSystemProperty(named = "migration.sourceArchive", matches = ".+")
    void preservesEveryPhysicalProductAndHistoricalLine() {
        Map<String, Long> expected = Map.of(
                "articulo", 91_451L,
                "ticketarticulo", 522_486L,
                "facturaarticulo", 315_298L,
                "albaranarticulo", 1_199L,
                "albaranproveedorarticulo", 27_922L,
                "extraarticulo", 12L);
        Set<String> articleIds = new HashSet<>();
        var result = new LegacyArchiveTableReader().readAll(
                Path.of(System.getProperty("migration.sourceArchive")), expected::containsKey,
                schema -> {}, row -> {
                    String name = row.value("NombreES");
                    assertTrue(name == null || name.length() <= 255,
                            () -> "NombreES exceeds DDL width in " + row.table() + " row " + row.logicalRowNumber());
                    if ("articulo".equals(row.table())) {
                        assertTrue(articleIds.add(row.value("ArticuloID")),
                                () -> "Duplicate article ID at row " + row.logicalRowNumber());
                    }
                });
        assertEquals(expected, result.rowsByTable());
        assertEquals(91_451, articleIds.size());
        assertEquals(Map.of(
                "articulo", 2L,
                "ticketarticulo", 21L,
                "facturaarticulo", 12L,
                "albaranarticulo", 0L,
                "albaranproveedorarticulo", 0L,
                "extraarticulo", 0L), result.reconstructedRowsByTable());
    }
}
