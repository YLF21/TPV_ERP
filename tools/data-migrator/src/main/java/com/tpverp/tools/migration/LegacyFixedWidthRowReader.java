package com.tpverp.tools.migration;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class LegacyFixedWidthRowReader implements AutoCloseable {

    private static final java.util.Set<String> HISTORICAL_LINE_TABLES = java.util.Set.of(
            "ticketarticulo", "facturaarticulo", "albaranarticulo",
            "albaranproveedorarticulo", "extraarticulo");

    private final LegacyDelimitedRowReader delegate;
    private final int expectedColumns;
    private List<String> pending;

    static LegacyFixedWidthRowReader forTable(Reader reader, String table,
            List<String> physicalColumns, int expectedColumns) {
        int nameIndex = physicalColumns.indexOf("NombreES");
        if (expectedColumns > 0 && nameIndex >= 0 && "articulo".equals(table)) {
            int articleId = physicalColumns.indexOf("ArticuloID");
            if (articleId >= 0) return new LegacyFixedWidthRowReader(reader, expectedColumns,
                    new int[]{articleId}, false, nameIndex, 255);
        }
        if (expectedColumns > 0 && nameIndex >= 0 && HISTORICAL_LINE_TABLES.contains(table)) {
            int documentId = physicalColumns.indexOf("DocumentoNo");
            int order = physicalColumns.indexOf("OrdenNo");
            if (documentId >= 0 && order >= 0) return new LegacyFixedWidthRowReader(reader, expectedColumns,
                    new int[]{documentId, order}, true, nameIndex, 255);
        }
        return new LegacyFixedWidthRowReader(reader, expectedColumns);
    }

    LegacyFixedWidthRowReader(Reader reader, int expectedColumns) {
        this(reader, expectedColumns, -1, -1, -1);
    }

    LegacyFixedWidthRowReader(Reader reader, int expectedColumns, int keyIndex, int nameIndex, int nameLimit) {
        this(reader, expectedColumns, keyIndex < 0 ? new int[0] : new int[]{keyIndex},
                false, nameIndex, nameLimit);
    }

    LegacyFixedWidthRowReader(Reader reader, int expectedColumns, int[] identityIndices,
            boolean numericIdentity, int nameIndex, int nameLimit) {
        this.delegate = new LegacyDelimitedRowReader(identityIndices.length == 0 || nameIndex < 0 ? reader
                : new LegacyPhysicalLineNormalizer(reader, expectedColumns, identityIndices,
                        numericIdentity, nameIndex, nameLimit));
        this.expectedColumns = expectedColumns;
    }

    Row nextRow() throws IOException {
        List<String> values = nextPhysicalRow();
        if (values == null) {
            return null;
        }
        int physicalRows = 1;
        if (expectedColumns <= 0 || values.size() >= expectedColumns) {
            return new Row(values, physicalRows);
        }
        List<String> continuation = delegate.nextRow();
        if (continuation == null) {
            return new Row(values, physicalRows);
        }
        if (continuation.size() >= expectedColumns || !canMerge(values, continuation)) {
            pending = continuation;
            return new Row(values, physicalRows);
        }
        List<String> merged = merge(values, continuation);
        if (merged.size() != expectedColumns) {
            pending = continuation;
            return new Row(values, physicalRows);
        }
        return new Row(merged, 2);
    }

    private List<String> nextPhysicalRow() throws IOException {
        if (pending == null) {
            return delegate.nextRow();
        }
        List<String> result = pending;
        pending = null;
        return result;
    }

    private static boolean canMerge(List<String> first, List<String> continuation) {
        return !first.isEmpty()
                && !continuation.isEmpty()
                && first.getLast() != null
                && continuation.getFirst() != null;
    }

    private static List<String> merge(List<String> first, List<String> continuation) {
        var merged = new ArrayList<String>(first.size() + continuation.size() - 1);
        merged.addAll(first.subList(0, first.size() - 1));
        merged.add(first.getLast() + "\r\n" + continuation.getFirst());
        merged.addAll(continuation.subList(1, continuation.size()));
        return Collections.unmodifiableList(merged);
    }

    @Override
    public void close() throws IOException {
        delegate.close();
    }

    record Row(List<String> values, int physicalRows) {
    }
}
