package com.tpverp.tools.migration;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CodingErrorAction;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZFile;

public final class LegacyArchiveAnalyzer {

    private static final long MAX_UNCOMPRESSED_BYTES = 64L * 1024 * 1024 * 1024;
    private static final long MAX_ENTRY_BYTES = 16L * 1024 * 1024 * 1024;
    private static final int MAX_ENTRIES = 10_000;
    private static final int MAX_METADATA_BYTES = 32 * 1024 * 1024;
    private static final Set<String> SAFE_METADATA_KEYS = Set.of(
            "Version.Version", "Version.MySQL",
            "Backup.Dump", "Backup.BLOB_BASE64", "Backup.DateTime");
    private static final Set<String> EXCLUDED_TECHNICAL_TABLES = Set.of("opcion");

    public MigrationAnalysisReport analyze(Path archivePath) {
        Path archive = archivePath.toAbsolutePath().normalize();
        if (!Files.isRegularFile(archive)) {
            throw new IllegalArgumentException("No existe el archivo de migracion seleccionado");
        }
        String archiveSha256 = sha256(archive);
        long archiveBytes = size(archive);
        var warnings = new ArrayList<String>();
        Scan scan = scan(archive);
        LegacyBackupSchema schema = LegacyBackupSchemaParser.parse(scan.schemaXml());
        var metadata = new LinkedHashMap<>(metadata(scan.marketBackupIni()));
        metadata.put("Schema.DBVersion", value(schema.databaseVersion()));
        validateMetadata(metadata, warnings);

        var tables = analyzeTables(archive, schema, warnings);
        long totalRows = tables.stream().mapToLong(MigrationTableAnalysis::rows).sum();
        long malformedRows = tables.stream().mapToLong(MigrationTableAnalysis::malformedRows).sum();
        long blockingMalformedRows = tables.stream()
                .filter(table -> !table.excludedFromMigration())
                .mapToLong(MigrationTableAnalysis::malformedRows)
                .sum();
        int nonEmptyTables = (int) tables.stream().filter(table -> table.bytes() > 0).count();
        if (blockingMalformedRows > 0) {
            warnings.add("Existen filas cuyo numero de columnas no coincide con STRU.XML");
        }
        if (malformedRows > blockingMalformedRows) {
            warnings.add("Existen filas variables en tablas tecnicas excluidas de la migracion");
        }
        if (archiveBytes != size(archive) || !archiveSha256.equals(sha256(archive))) {
            throw new IllegalArgumentException("La copia cambio mientras se estaba analizando");
        }
        return new MigrationAnalysisReport(
                "Migración de datos",
                archiveBytes,
                scan.uncompressedBytes(),
                archiveSha256,
                Instant.now().toString(),
                metadata,
                scan.entries(),
                tables.size(),
                nonEmptyTables,
                totalRows,
                malformedRows,
                blockingMalformedRows,
                warnings,
                tables);
    }

    private Scan scan(Path archive) {
        byte[] schema = null;
        byte[] marketBackup = null;
        int entries = 0;
        long uncompressed = 0;
        try (var sevenZ = SevenZFile.builder().setPath(archive).get()) {
            SevenZArchiveEntry entry;
            while ((entry = sevenZ.getNextEntry()) != null) {
                entries++;
                if (entries > MAX_ENTRIES) {
                    throw new IllegalArgumentException("La copia contiene demasiadas entradas");
                }
                validateEntry(entry);
                uncompressed = Math.addExact(uncompressed, Math.max(0, entry.getSize()));
                if (uncompressed > MAX_UNCOMPRESSED_BYTES) {
                    throw new IllegalArgumentException("La copia supera el tamano descomprimido permitido");
                }
                if (entry.isDirectory()) {
                    continue;
                }
                if ("STRU.XML".equalsIgnoreCase(entry.getName())) {
                    schema = readEntry(sevenZ, entry, MAX_METADATA_BYTES);
                } else if ("MarketBackup.ini".equalsIgnoreCase(entry.getName())) {
                    marketBackup = readEntry(sevenZ, entry, MAX_METADATA_BYTES);
                } else {
                    drain(sevenZ);
                }
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("No se pudo leer la copia seleccionada", exception);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("El tamano declarado de la copia no es valido", exception);
        }
        if (schema == null) {
            throw new IllegalArgumentException("La copia no contiene el esquema interno requerido");
        }
        if (marketBackup == null) {
            throw new IllegalArgumentException("La copia no contiene los metadatos internos requeridos");
        }
        return new Scan(entries, uncompressed, schema, marketBackup);
    }

    private List<MigrationTableAnalysis> analyzeTables(
            Path archive, LegacyBackupSchema schema, List<String> warnings) {
        var tables = new ArrayList<MigrationTableAnalysis>();
        try (var sevenZ = SevenZFile.builder().setPath(archive).get()) {
            SevenZArchiveEntry entry;
            while ((entry = sevenZ.getNextEntry()) != null) {
                validateEntry(entry);
                if (entry.isDirectory() || !entry.getName().toLowerCase(Locale.ROOT).endsWith(".dat")) {
                    drain(sevenZ);
                    continue;
                }
                String table = entry.getName().substring(0, entry.getName().length() - 4)
                        .toLowerCase(Locale.ROOT);
                boolean excludedFromMigration = EXCLUDED_TECHNICAL_TABLES.contains(table);
                List<String> columns = schema.columns(table);
                if (columns.isEmpty()) {
                    warnings.add("No existe esquema para la tabla " + table);
                }
                long rows = 0;
                long malformed = 0;
                long reconstructed = 0;
                var observedColumnCounts = new java.util.TreeMap<Integer, Long>();
                List<String> physical = schema.physicalColumns(table);
                try (var reader = LegacyFixedWidthRowReader.forTable(new InputStreamReader(
                        new SevenZEntryInputStream(sevenZ), StandardCharsets.UTF_8.newDecoder()
                                .onMalformedInput(CodingErrorAction.REPORT)
                                .onUnmappableCharacter(CodingErrorAction.REPORT)),
                        table, physical, excludedFromMigration ? 0 : columns.size())) {
                    LegacyFixedWidthRowReader.Row parsedRow;
                    while ((parsedRow = reader.nextRow()) != null) {
                        List<String> row = parsedRow.values();
                        if (row.size() == 1 && row.getFirst() != null && row.getFirst().isEmpty()) {
                            continue;
                        }
                        rows++;
                        if (parsedRow.physicalRows() > 1) {
                            reconstructed++;
                        }
                        observedColumnCounts.merge(row.size(), 1L, Long::sum);
                        if (!columns.isEmpty() && row.size() != columns.size()) {
                            malformed++;
                        }
                    }
                }
                tables.add(new MigrationTableAnalysis(
                        table, Math.max(0, entry.getSize()), columns.size(), rows, malformed, reconstructed,
                        excludedFromMigration, observedColumnCounts));
            }
        } catch (IOException exception) {
            throw new IllegalArgumentException("No se pudieron analizar las tablas DAT", exception);
        }
        return List.copyOf(tables);
    }

    private static void validateEntry(SevenZArchiveEntry entry) {
        String name = entry.getName();
        if (name == null || name.isBlank() || name.contains("/") || name.contains("\\")
                || name.equals("..") || name.startsWith("..")) {
            throw new IllegalArgumentException("La copia contiene una ruta interna no permitida");
        }
        if (entry.getSize() > MAX_ENTRY_BYTES) {
            throw new IllegalArgumentException("La entrada " + name + " supera el limite permitido");
        }
    }

    private static byte[] readEntry(SevenZFile sevenZ, SevenZArchiveEntry entry, int maximum)
            throws IOException {
        if (entry.getSize() > maximum) {
            throw new IllegalArgumentException("La entrada " + entry.getName() + " es demasiado grande");
        }
        var output = new ByteArrayOutputStream((int) Math.max(0, entry.getSize()));
        byte[] buffer = new byte[8192];
        int read;
        while ((read = sevenZ.read(buffer)) >= 0) {
            output.write(buffer, 0, read);
            if (output.size() > maximum) {
                throw new IllegalArgumentException("La entrada " + entry.getName() + " es demasiado grande");
            }
        }
        return output.toByteArray();
    }

    private static void drain(SevenZFile sevenZ) throws IOException {
        byte[] buffer = new byte[8192];
        while (sevenZ.read(buffer) >= 0) {
            // Consume the current entry without writing it to disk.
        }
    }

    private static Map<String, String> metadata(byte[] ini) {
        var result = new LinkedHashMap<String, String>();
        String section = "";
        for (String rawLine : new String(ini, StandardCharsets.UTF_8).split("\\R")) {
            String line = rawLine.strip();
            if (line.startsWith("[") && line.endsWith("]")) {
                section = line.substring(1, line.length() - 1).trim();
                continue;
            }
            int separator = line.indexOf('=');
            if (separator <= 0) {
                continue;
            }
            String rawKey = line.substring(0, separator).trim();
            String key = section + "." + rawKey;
            if (SAFE_METADATA_KEYS.contains(key)) {
                result.put(key, line.substring(separator + 1).trim());
            } else if ("Version".equals(section)
                    && !Set.of("Version", "OSVersion", "OSName", "MySQL", "HardDiskSN")
                            .contains(rawKey)) {
                String version = line.substring(separator + 1).trim();
                if (version.matches("[0-9]+(?:\\.[0-9]+){0,3}(?:[-+][A-Za-z0-9.]+)?")) {
                    result.putIfAbsent("Version.Application", version);
                }
            }
        }
        return result;
    }

    private static void validateMetadata(Map<String, String> metadata, List<String> warnings) {
        String product = metadata.get("Version.Application");
        String schema = metadata.get("Schema.DBVersion");
        if (product == null || product.isBlank()) {
            warnings.add("La copia no declara una version de aplicacion compatible");
        }
        if (schema == null || schema.isBlank()) {
            warnings.add("La copia no declara una version de esquema");
        }
        if (!"0".equals(metadata.get("Backup.Dump"))) {
            warnings.add("El modo Dump del backup no es el esperado");
        }
    }

    private static String sha256(Path path) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var input = Files.newInputStream(path)) {
                byte[] buffer = new byte[64 * 1024];
                int read;
                while ((read = input.read(buffer)) >= 0) {
                    digest.update(buffer, 0, read);
                }
            }
            return HexFormat.of().withUpperCase().formatHex(digest.digest());
        } catch (IOException | NoSuchAlgorithmException exception) {
            throw new IllegalStateException("No se pudo calcular SHA-256", exception);
        }
    }

    private static long size(Path path) {
        try {
            return Files.size(path);
        } catch (IOException exception) {
            throw new IllegalStateException("No se pudo obtener el tamano de la copia", exception);
        }
    }

    private static String value(String value) {
        return value == null ? "" : value;
    }

    private record Scan(int entries, long uncompressedBytes, byte[] schemaXml, byte[] marketBackupIni) {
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
