package com.tpverp.tools.migration;

import java.io.IOException;
import java.io.Reader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class LegacyFixedWidthRowReader implements AutoCloseable {

    private final LegacyDelimitedRowReader delegate;
    private final int expectedColumns;
    private List<String> pending;

    LegacyFixedWidthRowReader(Reader reader, int expectedColumns) {
        this.delegate = new LegacyDelimitedRowReader(reader);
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
