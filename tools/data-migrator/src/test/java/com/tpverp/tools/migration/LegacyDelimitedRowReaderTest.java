package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class LegacyDelimitedRowReaderTest {

    @Test
    void readsCrLfRecordsAndKeepsLoneLineFeedsInsideFields() throws Exception {
        List<List<String>> rows = rows("1,first\nsecond,3\r\n2,last,4\r\n");

        assertEquals(List.of(
                List.of("1", "first\nsecond", "3"),
                List.of("2", "last", "4")), rows);
    }

    @Test
    void decodesEscapesNullsBomAndTrailingEmptyFields() throws Exception {
        List<List<String>> rows = rows(
                "\uFEFF\\N,\\\\N,a\\,b,quote\\\"d,line\\nnext,tab\\tvalue,slash\\\\end,unknown\\q,\r\n");

        assertEquals(1, rows.size());
        assertNull(rows.getFirst().getFirst());
        assertEquals(List.of(
                        "\\N",
                        "a,b",
                        "quote\"d",
                        "line\nnext",
                        "tab\tvalue",
                        "slash\\end",
                        "unknown\\q",
                        ""),
                rows.getFirst().subList(1, rows.getFirst().size()));
    }

    @Test
    void readsQuotedCommasQuotesAndCrLf() throws Exception {
        List<List<String>> rows = rows("\"a,b\",\"line\r\ninside\",\"a\"\"b\"\r\n");

        assertEquals(List.of(List.of("a,b", "line\r\ninside", "a\"b")), rows);
    }

    @Test
    void doesNotCreateAnExtraRowAfterFinalRecordSeparator() throws Exception {
        assertEquals(List.of(List.of("a", "b")), rows("a,b\r\n"));
        assertEquals(List.of(), rows(""));
    }

    private static List<List<String>> rows(String contents) throws Exception {
        var result = new ArrayList<List<String>>();
        try (var reader = new LegacyDelimitedRowReader(new StringReader(contents))) {
            List<String> row;
            while ((row = reader.nextRow()) != null) {
                result.add(row);
            }
        }
        return result;
    }
}
