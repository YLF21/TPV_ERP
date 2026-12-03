package com.tpverp.tools.migration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;

final class LegacyArchiveTableReader {

    private static final long MAX_UNCOMPRESSED_BYTES = 64L * 1024 * 1024 * 1024;
    private static final long MAX_ENTRY_BYTES = 16L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 10_000;
    private static final int MAX_SCHEMA_BYTES = 32 * 1024 * 1024;

    LegacyArchiveReadResult read(
            Path archivePath,
            Set<String> allowedTables,
            Consumer<LegacyBackupRow> rowConsumer) {
        return readInternal(archivePath, allowedTables, ignored -> true, ignored -> {}, rowConsumer);
    }

    LegacyArchiveReadResult readAll(
            Path archivePath,
            java.util.function.Predicate<String> permitted,
            Consumer<LegacyBackupSchema> schemaConsumer,
            Consumer<LegacyBackupRow> rowConsumer) {
        return readInternal(archivePath, null, permitted, schemaConsumer, rowConsumer);
    }

    private LegacyArchiveReadResult readInternal(
            Path archivePath, Set<String> allowedTables,
            java.util.function.Predicate<String> permitted,
            Consumer<LegacyBackupSchema> schemaConsumer,
            Consumer<LegacyBackupRow> rowConsumer) {
        Path archive = validatedArchive(archivePath);
        long initialBytes = fileSize(archive);
        byte[] initialSha256 = sha256(archive);
        LegacyBackupSchema schema = readSchema(archive);
        Set<String> normalizedAllowlist = normalizeAllowlist(allowedTables == null
                ? schema.tableNames().stream().filter(permitted)
                        .collect(java.util.stream.Collectors.toSet()) : allowedTables);
        schemaConsumer.accept(schema);
        normalizedAllowlist.forEach(table -> {
            LegacyBackupSchema.Table definition = schema.table(table);
            if (definition == null || definition.physicalColumns().isEmpty()) {
                throw new IllegalArgumentException("Una tabla permitida no existe en el esquema interno");
            }
        });

        var rowsByTable = initializedCounts(normalizedAllowlist);
        var reconstructedRowsByTable = initializedCounts(normalizedAllowlist);
        var seenTables = new LinkedHashSet<String>();
        var entryBytesByTable = new LinkedHashMap<String, Long>();
        int entries = 0;
        long uncompressedBytes = 0;
        try (var sevenZ = SevenZFile.builder().setPath(archive).get()) {
            SevenZArchiveEntry entry;
            while ((entry = sevenZ.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ENTRIES) {
                    throw new IllegalArgumentException("La copia contiene demasiadas entradas");
                }
                validateEntry(entry);
                uncompressedBytes = addUncompressedBytes(uncompressedBytes, entry.getSize());
                if (entry.isDirectory()) {
                    continue;
                }
                String table = dataTableName(entry.getName());
                if (table != null) entryBytesByTable.put(table, entry.getSize());
                if (table == null || !normalizedAllowlist.contains(table)) {
                    drain(sevenZ);
                    continue;
                }
                if (!seenTables.add(table)) {
                    throw new IllegalArgumentException("La copia repite una tabla permitida");
                }
                LegacyBackupSchema.Table definition = schema.table(table);
                readTable(sevenZ, definition, rowConsumer, rowsByTable, reconstructedRowsByTable);
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("No se pudo leer la copia seleccionada");
        }
        if (!seenTables.containsAll(normalizedAllowlist)) {
            throw new IllegalArgumentException("La copia no contiene todas las tablas permitidas");
        }
        if (initialBytes != fileSize(archive)
                || !MessageDigest.isEqual(initialSha256, sha256(archive))) {
            throw new IllegalArgumentException("La copia cambio durante la lectura");
        }
        return new LegacyArchiveReadResult(schema, rowsByTable, reconstructedRowsByTable,
                entryBytesByTable, entries, uncompressedBytes);
    }

    private static void readTable(
            SevenZFile sevenZ,
            LegacyBackupSchema.Table definition,
            Consumer<LegacyBackupRow> rowConsumer,
            Map<String, Long> rowsByTable,
            Map<String, Long> reconstructedRowsByTable) throws IOException {
        String table = definition.name();
        int expectedColumns = definition.physicalColumns().size();
        long logicalRowNumber = 0;
        long reconstructedRows = 0;
        try (var reader = LegacyFixedWidthRowReader.forTable(new InputStreamReader(
                new SevenZEntryInputStream(sevenZ), StandardCharsets.UTF_8.newDecoder()
                        .onMalformedInput(CodingErrorAction.REPORT)
                        .onUnmappableCharacter(CodingErrorAction.REPORT)), table,
                        definition.physicalColumns(), expectedColumns)) {
            LegacyFixedWidthRowReader.Row parsedRow;
            while ((parsedRow = reader.nextRow()) != null) {
                List<String> values = parsedRow.values();
                if (values.size() == 1 && values.getFirst() != null && values.getFirst().isEmpty()) {
                    continue;
                }
                if (values.size() != expectedColumns) {
                    throw new IllegalArgumentException("Una fila no coincide con el esquema permitido");
                }
                logicalRowNumber++;
                if (parsedRow.physicalRows() > 1) {
                    reconstructedRows++;
                }
                LegacyBackupRow row = new LegacyBackupRow(
                        definition, values, logicalRowNumber, parsedRow.physicalRows());
                try {
                    rowConsumer.accept(row);
                } catch (RuntimeException exception) {
                    throw new IllegalArgumentException("No se pudo procesar una fila permitida");
                }
            }
        }
        rowsByTable.put(table, logicalRowNumber);
        reconstructedRowsByTable.put(table, reconstructedRows);
    }

    private static LegacyBackupSchema readSchema(Path archive) {
        byte[] schemaBytes = null;
        int entries = 0;
        long uncompressedBytes = 0;
        try (var sevenZ = SevenZFile.builder().setPath(archive).get()) {
            SevenZArchiveEntry entry;
            while ((entry = sevenZ.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ENTRIES) {
                    throw new IllegalArgumentException("La copia contiene demasiadas entradas");
                }
                validateEntry(entry);
                uncompressedBytes = addUncompressedBytes(uncompressedBytes, entry.getSize());
                if (entry.isDirectory()) {
                    continue;
                }
                if ("STRU.XML".equalsIgnoreCase(entry.getName())) {
                    if (schemaBytes != null) {
                        throw new IllegalArgumentException("La copia repite el esquema interno");
                    }
                    schemaBytes = readEntry(sevenZ, MAX_SCHEMA_BYTES);
                } else {
                    drain(sevenZ);
                }
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("No se pudo leer el esquema interno");
        }
        if (schemaBytes == null) {
            throw new IllegalArgumentException("La copia no contiene el esquema interno requerido");
        }
        return LegacyBackupSchemaParser.parse(schemaBytes);
    }

    private static Set<String> normalizeAllowlist(Set<String> allowedTables) {
        if (allowedTables == null || allowedTables.isEmpty()) {
            throw new IllegalArgumentException("No se indicaron tablas permitidas");
        }
        var normalized = new ArrayList<String>();
        for (String table : allowedTables) {
            if (table == null || !table.matches("[A-Za-z0-9_]+")) {
                throw new IllegalArgumentException("La lista de tablas permitidas no es valida");
            }
            normalized.add(table.toLowerCase(Locale.ROOT));
        }
        normalized.sort(String.CASE_INSENSITIVE_ORDER);
        return java.util.Collections.unmodifiableSet(new LinkedHashSet<>(normalized));
    }

    private static Map<String, Long> initializedCounts(Set<String> tables) {
        var counts = new LinkedHashMap<String, Long>();
        tables.forEach(table -> counts.put(table, 0L));
        return counts;
    }

    private static Path validatedArchive(Path archivePath) {
        if (archivePath == null) {
            throw new IllegalArgumentException("No existe el archivo de migracion seleccionado");
        }
        Path archive = archivePath.toAbsolutePath().normalize();
        if (!Files.isRegularFile(archive)) {
            throw new IllegalArgumentException("No existe el archivo de migracion seleccionado");
        }
        return archive;
    }

    private static long fileSize(Path archive) {
        try {
            return Files.size(archive);
        } catch (IOException exception) {
            throw new IllegalArgumentException("No se pudo validar la copia seleccionada");
        }
    }

    private static byte[] sha256(Path archive) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (InputStream input = Files.newInputStream(archive)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return digest.digest();
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new IllegalArgumentException("No se pudo validar la copia seleccionada");
        }
    }

    private static void validateEntry(SevenZArchiveEntry entry) {
        String name = entry.getName();
        if (name == null || name.isBlank() || name.contains("/") || name.contains("\\")
                || name.equals("..") || name.startsWith("..")) {
            throw new IllegalArgumentException("La copia contiene una ruta interna no permitida");
        }
        if (entry.getSize() < 0 || entry.getSize() > MAX_ENTRY_BYTES) {
            throw new IllegalArgumentException("Una entrada supera el limite permitido");
        }
    }

    private static long addUncompressedBytes(long current, long entryBytes) {
        try {
            long result = Math.addExact(current, entryBytes);
            if (result > MAX_UNCOMPRESSED_BYTES) {
                throw new IllegalArgumentException("La copia supera el tamano descomprimido permitido");
            }
            return result;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("El tamano declarado de la copia no es valido");
        }
    }

    private static byte[] readEntry(SevenZFile sevenZ, int maximum) throws IOException {
        var output = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = sevenZ.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
            if (output.size() > maximum) {
                throw new IllegalArgumentException("El esquema interno supera el limite permitido");
            }
        }
        return output.toByteArray();
    }

    private static String dataTableName(String entryName) {
        String lower = entryName.toLowerCase(Locale.ROOT);
        if (!lower.endsWith(".dat")) {
            return null;
        }
        return lower.substring(0, lower.length() - 4);
    }

    private static void drain(SevenZFile sevenZ) throws IOException {
        byte[] buffer = new byte[8192];
        while (sevenZ.read(buffer) >= 0) {
            // Consume the current entry without creating files.
        }
    }

    private static final class SevenZEntryInputStream extends InputStream {

        private final SevenZFile sevenZ;

        private SevenZEntryInputStream(SevenZFile sevenZ) {
            this.sevenZ = sevenZ;
        }

        @Override
        public int read() throws IOException {
            return sevenZ.read();
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            return sevenZ.read(bytes, offset, length);
        }

        @Override
        public void close() {
            // The archive owns the stream and advances to the next entry.
        }
    }
}
