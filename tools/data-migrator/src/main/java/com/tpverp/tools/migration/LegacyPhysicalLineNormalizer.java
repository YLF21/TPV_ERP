package com.tpverp.tools.migration;

import java.io.IOException;
import java.io.PushbackReader;
import java.io.Reader;
import java.io.StringReader;
import java.util.ArrayDeque;
import java.util.List;

/** Repairs a provably literal opening quote without reinterpreting legitimate quoted rows. */
final class LegacyPhysicalLineNormalizer extends Reader {
    private static final int MAX_PHYSICAL_LINE = 64 * 1024 * 1024;
    private final PushbackReader input;
    private final int expectedColumns;
    private final int[] identityIndices;
    private final boolean numericIdentity;
    private final int nameIndex;
    private final int nameLimit;
    private final ArrayDeque<String> pendingLines = new ArrayDeque<>();
    private String output = "";
    private int offset;
    private boolean endOfFile;

    LegacyPhysicalLineNormalizer(Reader reader, int expectedColumns, int[] identityIndices,
            boolean numericIdentity, int nameIndex, int nameLimit) {
        input = new PushbackReader(reader, 1);
        this.expectedColumns = expectedColumns;
        this.identityIndices = identityIndices.clone();
        this.numericIdentity = numericIdentity;
        this.nameIndex = nameIndex;
        this.nameLimit = nameLimit;
    }

    @Override public int read(char[] chars, int start, int length) throws IOException {
        if (start < 0 || length < 0 || start + length > chars.length) throw new IndexOutOfBoundsException();
        if (length == 0) return 0;
        if (endOfFile) return -1;
        if (offset >= output.length()) {
            output = normalizedNextLine(); offset = 0;
            if (output == null) { endOfFile = true; return -1; }
        }
        int count = Math.min(length, output.length() - offset);
        output.getChars(offset, offset + count, chars, start);
        offset += count;
        return count;
    }

    private String normalizedNextLine() throws IOException {
        String first = pendingLines.pollFirst();
        if (first == null) first = physicalLine();
        if (first == null) return null;
        int quote = literalOpeningQuote(first);
        if (quote < 0 || !first.endsWith("\r\n")) return first;
        String escaped = first.substring(0, quote) + "\\" + first.substring(quote);
        List<String> literal = parse(escaped);
        if (literal == null || literal.size() != expectedColumns || !validIdentity(literal)) return first;
        String second = physicalLine();
        if (second == null) return first;
        pendingLines.addLast(second);
        List<String> following = parse(second);
        if (following == null || following.size() != expectedColumns || !validIdentity(following)
                || sameIdentity(literal, following)) return first;
        var strictInput = new StringBuilder(first).append(second);
        while (true) {
            List<String> quoted = parse(strictInput.toString());
            if (quoted == null || quoted.size() <= nameIndex || quoted.get(nameIndex) == null)
                throw new IOException("AMBIGUOUS_SOURCE_QUOTE");
            if (quoted.get(nameIndex).length() > nameLimit) return escaped;
            if (containsUnescapedQuoteAfterOpening(strictInput, quote)
                    || strictInput.length() > MAX_PHYSICAL_LINE)
                throw new IOException("AMBIGUOUS_SOURCE_QUOTE");
            String next = physicalLine();
            if (next == null) throw new IOException("AMBIGUOUS_SOURCE_QUOTE");
            pendingLines.addLast(next);
            strictInput.append(next);
        }
    }

    private boolean validIdentity(List<String> fields) {
        for (int index : identityIndices) {
            String value = fields.get(index);
            if (value == null || value.isBlank() || value.length() > 20) return false;
            if (numericIdentity) {
                try { Long.parseLong(value); }
                catch (NumberFormatException exception) { return false; }
            }
        }
        return true;
    }

    private boolean sameIdentity(List<String> first, List<String> second) {
        for (int index : identityIndices) {
            if (!first.get(index).equals(second.get(index))) return false;
        }
        return true;
    }

    private int literalOpeningQuote(String line) {
        int fields = 0;
        int quote = -1;
        boolean escaped = false;
        for (int index = 0; index < line.length(); index++) {
            char character = line.charAt(index);
            if (escaped) { escaped = false; continue; }
            if (character == '\\') { escaped = true; continue; }
            if (character == ',') { fields++; continue; }
            if (character == '"') {
                if (quote >= 0) return -1;
                if (fields != nameIndex || index == 0 || line.charAt(index - 1) != ',') return -1;
                quote = index;
            }
        }
        return quote;
    }

    private static boolean containsUnescapedQuoteAfterOpening(CharSequence text, int opening) {
        boolean escaped = false;
        for (int index = opening + 1; index < text.length(); index++) {
            char character = text.charAt(index);
            if (escaped) { escaped = false; continue; }
            if (character == '\\') { escaped = true; continue; }
            if (character == '"') return true;
        }
        return false;
    }

    private static List<String> parse(String text) throws IOException {
        try (var reader = new LegacyDelimitedRowReader(new StringReader(text))) {
            List<String> row = reader.nextRow();
            return reader.nextRow() == null ? row : null;
        }
    }

    private String physicalLine() throws IOException {
        var result = new StringBuilder();
        int character;
        while ((character = input.read()) >= 0) {
            result.append((char) character);
            if (result.length() > MAX_PHYSICAL_LINE) throw new IOException("SOURCE_PHYSICAL_LINE_TOO_LONG");
            if (character == '\r') {
                int next = input.read();
                if (next == '\n') { result.append('\n'); return result.toString(); }
                if (next >= 0) input.unread(next);
            }
        }
        return result.isEmpty() ? null : result.toString();
    }

    @Override public void close() throws IOException { input.close(); }
}
