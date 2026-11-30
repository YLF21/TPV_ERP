package com.tpverp.tools.migration;

import java.io.IOException;
import java.io.PushbackReader;
import java.io.Reader;
import java.util.ArrayList;
import java.util.List;

final class LegacyDelimitedRowReader implements AutoCloseable {

    private static final int MAX_FIELDS_PER_ROW = 10_000;
    private static final int MAX_FIELD_CHARACTERS = 64 * 1024 * 1024;

    private final PushbackReader reader;
    private boolean endOfFile;
    private boolean firstCharacter = true;

    LegacyDelimitedRowReader(Reader reader) {
        this.reader = new PushbackReader(reader, 2);
    }

    List<String> nextRow() throws IOException {
        if (endOfFile) {
            return null;
        }
        var fields = new ArrayList<String>();
        var field = new StringBuilder();
        var rawFieldPrefix = new StringBuilder(3);
        boolean quoted = false;
        boolean fieldWasQuoted = false;
        boolean escaped = false;
        boolean sawContent = false;
        while (true) {
            int value = reader.read();
            if (value < 0) {
                endOfFile = true;
                if (!sawContent && fields.isEmpty() && field.isEmpty()) {
                    return null;
                }
                addField(fields, field, rawFieldPrefix, fieldWasQuoted);
                return java.util.Collections.unmodifiableList(new ArrayList<>(fields));
            }
            sawContent = true;
            char character = (char) value;
            if (firstCharacter) {
                firstCharacter = false;
                if (character == '\uFEFF') {
                    sawContent = false;
                    continue;
                }
            }
            if (escaped) {
                escaped = false;
                appendRawPrefix(rawFieldPrefix, character);
                if (character != '\r' && character != '\n') {
                    appendEscape(field, character);
                    ensureFieldLimit(field);
                    continue;
                }
            }
            if (character == '\\') {
                appendRawPrefix(rawFieldPrefix, character);
                escaped = true;
                field.append(character);
                ensureFieldLimit(field);
                continue;
            }
            if (character == '"') {
                appendRawPrefix(rawFieldPrefix, character);
                if (quoted) {
                    int next = reader.read();
                    if (next == '"') {
                        appendRawPrefix(rawFieldPrefix, (char) next);
                        field.append('"');
                        ensureFieldLimit(field);
                    } else {
                        quoted = false;
                        if (next >= 0) {
                            reader.unread(next);
                        }
                    }
                } else if (field.isEmpty()) {
                    quoted = true;
                    fieldWasQuoted = true;
                } else {
                    field.append(character);
                    ensureFieldLimit(field);
                }
                continue;
            }
            if (!quoted && character == ',') {
                addField(fields, field, rawFieldPrefix, fieldWasQuoted);
                field.setLength(0);
                rawFieldPrefix.setLength(0);
                fieldWasQuoted = false;
                continue;
            }
            if (!quoted && character == '\r') {
                int next = reader.read();
                if (next == '\n') {
                    addField(fields, field, rawFieldPrefix, fieldWasQuoted);
                    return java.util.Collections.unmodifiableList(new ArrayList<>(fields));
                }
                appendRawPrefix(rawFieldPrefix, character);
                field.append(character);
                ensureFieldLimit(field);
                if (next >= 0) {
                    reader.unread(next);
                }
                continue;
            }
            appendRawPrefix(rawFieldPrefix, character);
            field.append(character);
            ensureFieldLimit(field);
        }
    }

    private static void appendEscape(StringBuilder field, char escaped) {
        if (field.length() > 0 && field.charAt(field.length() - 1) == '\\') {
            field.setLength(field.length() - 1);
        }
        switch (escaped) {
            case '0' -> field.append('\0');
            case 'b' -> field.append('\b');
            case 'n' -> field.append('\n');
            case 'r' -> field.append('\r');
            case 't' -> field.append('\t');
            case 'Z' -> field.append((char) 26);
            case '\\' -> field.append('\\');
            case ',', '"', '\'' -> field.append(escaped);
            default -> {
                field.append('\\');
                field.append(escaped);
            }
        }
    }

    private static String value(StringBuilder field, StringBuilder rawFieldPrefix, boolean fieldWasQuoted) {
        return !fieldWasQuoted && "\\N".contentEquals(rawFieldPrefix) ? null : field.toString();
    }

    private static void addField(
            List<String> fields,
            StringBuilder field,
            StringBuilder rawFieldPrefix,
            boolean fieldWasQuoted) throws IOException {
        if (fields.size() >= MAX_FIELDS_PER_ROW) {
            throw new IOException("La fila supera el numero maximo de columnas permitido");
        }
        fields.add(value(field, rawFieldPrefix, fieldWasQuoted));
    }

    private static void appendRawPrefix(StringBuilder rawFieldPrefix, char character) {
        if (rawFieldPrefix.length() < 3) {
            rawFieldPrefix.append(character);
        }
    }

    private static void ensureFieldLimit(StringBuilder field) throws IOException {
        if (field.length() > MAX_FIELD_CHARACTERS) {
            throw new IOException("Un campo supera el tamano maximo permitido");
        }
    }

    @Override
    public void close() throws IOException {
        reader.close();
    }
}
