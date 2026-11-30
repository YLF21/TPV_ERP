package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LegacyBackupRowTest {

    @Test
    void resolvesPhysicalValuesByColumnWithoutConvertingTheirRepresentation() {
        LegacyBackupSchema schema = new LegacyBackupSchema(
                "1", Map.of("ticket", List.of("Total", "DocumentoNo", "Cliente")));
        LegacyBackupRow row = new LegacyBackupRow(
                schema.table("TICKET"),
                Arrays.asList(null, "0000123", "12.3400"),
                7,
                2);

        assertNull(row.value("cliente"));
        assertEquals("0000123", row.value("DOCUMENTONO"));
        assertEquals("12.3400", row.value("total"));
        assertEquals("ticket", row.table());
        assertEquals(7, row.logicalRowNumber());
        assertEquals(2, row.physicalRows());
        assertTrue(row.hasColumn("ClIeNtE"));
        assertFalse(row.hasColumn("missing"));
    }

    @Test
    void unknownColumnErrorDoesNotEchoTheRequestedName() {
        LegacyBackupSchema schema = new LegacyBackupSchema(
                "1", Map.of("ticket", List.of("DocumentoNo")));
        LegacyBackupRow row = new LegacyBackupRow(
                schema.table("ticket"), List.of("1"), 1, 1);

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> row.value("private-customer-value"));

        assertFalse(exception.getMessage().contains("private-customer-value"));
    }
}
