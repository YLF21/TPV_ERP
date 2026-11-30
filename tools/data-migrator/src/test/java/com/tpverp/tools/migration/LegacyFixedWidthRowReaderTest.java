package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.StringReader;
import org.junit.jupiter.api.Test;

class LegacyFixedWidthRowReaderTest {

    @Test
    void reconstructsARecordSplitByAnEmbeddedCrLf() throws Exception {
        try (var reader = new LegacyFixedWidthRowReader(
                new StringReader("a,b\r\ncontinued,c,d\r\n"), 4)) {
            LegacyFixedWidthRowReader.Row row = reader.nextRow();

            assertEquals(2, row.physicalRows());
            assertEquals(java.util.List.of("a", "b\r\ncontinued", "c", "d"), row.values());
            assertEquals(null, reader.nextRow());
        }
    }

    @Test
    void preservesSeveralShortRowsWhenAPairDoesNotReachTheExpectedWidth() throws Exception {
        try (var reader = new LegacyFixedWidthRowReader(
                new StringReader("a,b,c,d,e\r\ncontinued\r\nmore\r\nx,y,z\r\n"), 7)) {
            assertEquals(java.util.List.of("a", "b", "c", "d", "e"), reader.nextRow().values());
            assertEquals(java.util.List.of("continued"), reader.nextRow().values());
            assertEquals(java.util.List.of("more"), reader.nextRow().values());
            assertEquals(java.util.List.of("x", "y", "z"), reader.nextRow().values());
        }
    }

    @Test
    void leavesAShortRecordSeparateFromTheNextCompleteRecord() throws Exception {
        try (var reader = new LegacyFixedWidthRowReader(
                new StringReader("broken\r\n1,2,3\r\n"), 3)) {
            assertEquals(java.util.List.of("broken"), reader.nextRow().values());
            assertEquals(java.util.List.of("1", "2", "3"), reader.nextRow().values());
        }
    }
}
