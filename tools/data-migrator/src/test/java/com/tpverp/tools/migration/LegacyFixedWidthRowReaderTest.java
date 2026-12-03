package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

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

    @Test
    void restoresTwoLiteralInitialQuotesWithoutSwallowingTheInterveningProduct() throws Exception {
        String source = "A,\"alpha,10\r\nB,Middle,20\r\nC,\"beta,30\r\nD,Last,40\r\n";
        try (var reader = new LegacyFixedWidthRowReader(new StringReader(source), 3, 0, 1, 12)) {
            assertEquals(java.util.List.of("A", "\"alpha", "10"), reader.nextRow().values());
            assertEquals(java.util.List.of("B", "Middle", "20"), reader.nextRow().values());
            assertEquals(java.util.List.of("C", "\"beta", "30"), reader.nextRow().values());
            assertEquals(java.util.List.of("D", "Last", "40"), reader.nextRow().values());
            assertEquals(null, reader.nextRow());
        }
    }

    @Test
    void keepsRealQuotedCommaCrLfAndBackslashEscape() throws Exception {
        String source = "A,\"alpha,beta\",10\r\nB,\"line\r\ninside\",20\r\nC,slash\\\"quote,30\r\n";
        try (var reader = new LegacyFixedWidthRowReader(new StringReader(source), 3, 0, 1, 255)) {
            assertEquals(java.util.List.of("A", "alpha,beta", "10"), reader.nextRow().values());
            assertEquals(java.util.List.of("B", "line\r\ninside", "20"), reader.nextRow().values());
            assertEquals(java.util.List.of("C", "slash\"quote", "30"), reader.nextRow().values());
            assertEquals(null, reader.nextRow());
        }
    }

    @Test
    void failsClosedWhenBothPhysicalAndQuotedInterpretationsFitTheDeclaredName() throws Exception {
        String source = "A,\"a,1\r\nB,b,2\r\n";
        try (var reader = new LegacyFixedWidthRowReader(new StringReader(source), 3, 0, 1, 255)) {
            assertThrows(java.io.IOException.class, reader::nextRow);
        }
    }

    @Test
    void doesNotRepairAnIncorrectWidthJustBecauseAnOpeningQuoteIsPresent() throws Exception {
        String source = "A,\"alpha,10\r\nB,short\r\n";
        try (var reader = new LegacyFixedWidthRowReader(new StringReader(source), 3, 0, 1, 8)) {
            var row = reader.nextRow();
            org.junit.jupiter.api.Assertions.assertNotEquals(3, row.values().size());
        }
    }

    @Test
    void recognizesDifferentHistoricalLinesEvenWhenTheSkuRepeats() throws Exception {
        String source = "7,ABC,\"first,1\r\n7,ABC,Middle,2\r\n7,ABC,\"last,3\r\n7,ABC,After,4\r\n";
        try (var reader = new LegacyFixedWidthRowReader(new StringReader(source), 4,
                new int[]{0, 3}, true, 2, 8)) {
            assertEquals(java.util.List.of("7", "ABC", "\"first", "1"), reader.nextRow().values());
            assertEquals(java.util.List.of("7", "ABC", "Middle", "2"), reader.nextRow().values());
            assertEquals(java.util.List.of("7", "ABC", "\"last", "3"), reader.nextRow().values());
            assertEquals(java.util.List.of("7", "ABC", "After", "4"), reader.nextRow().values());
            assertEquals(null, reader.nextRow());
            assertEquals(null, reader.nextRow());
        }
    }

    @Test
    void ignoresEscapedCommasBeforeTheNameWhenLocatingThePhysicalColumn() throws Exception {
        String source = "7,ABC\\,alt,\"first,1\r\n7,ABC,Middle,2\r\n";
        try (var reader = new LegacyFixedWidthRowReader(new StringReader(source), 4,
                new int[]{0, 3}, true, 2, 8)) {
            assertEquals(java.util.List.of("7", "ABC,alt", "\"first", "1"), reader.nextRow().values());
            assertEquals(java.util.List.of("7", "ABC", "Middle", "2"), reader.nextRow().values());
        }
    }
}
