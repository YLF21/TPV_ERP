package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.apache.commons.compress.archivers.sevenz.SevenZArchiveEntry;
import org.apache.commons.compress.archivers.sevenz.SevenZOutputFile;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LegacyArchiveTableReaderTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void streamsAllowlistedBusinessRowsUsingAlphabeticalPhysicalColumns() throws Exception {
        Path archive = temporaryDirectory.resolve("migration-copy.BHB");
        var entries = new LinkedHashMap<String, byte[]>();
        entries.put("articulo.dat", bytes("A-1,Product,12.3400\r\n"));
        entries.put("cliente.dat", bytes("\\N,200,Customer\r\n"));
        entries.put("stock.dat", bytes("1,A-1,5.0000\r\n"));
        entries.put("ticket.dat", bytes("300,2026-08-11,first part\r\ncontinued,9.9900\r\n"));
        entries.put("opcion.dat", bytes("private-technical-value\r\n"));
        entries.put("STRU.XML", bytes(schemaXml()));
        createArchive(archive, entries);

        var rows = new LinkedHashMap<String, List<LegacyBackupRow>>();
        LegacyArchiveReadResult result = new LegacyArchiveTableReader().read(
                archive,
                Set.of("ARTICULO", "cliente", "Stock", "ticket"),
                row -> rows.computeIfAbsent(row.table(), ignored -> new ArrayList<>()).add(row));

        assertEquals(List.of("NombreES", "ArticuloID", "PrecioDetalle"),
                result.schema().columns("articulo"));
        assertEquals(List.of("ArticuloID", "NombreES", "PrecioDetalle"),
                result.schema().physicalColumns("ARTICULO"));
        assertEquals(Map.of("articulo", 1L, "cliente", 1L, "stock", 1L, "ticket", 1L),
                result.rowsByTable());
        assertEquals(Map.of("articulo", 0L, "cliente", 0L, "stock", 0L, "ticket", 1L),
                result.reconstructedRowsByTable());

        LegacyBackupRow product = rows.get("articulo").getFirst();
        assertEquals("A-1", product.value("articuloid"));
        assertEquals("Product", product.value("NOMBREES"));
        assertEquals("12.3400", product.value("PrecioDetalle"));

        LegacyBackupRow customer = rows.get("cliente").getFirst();
        assertNull(customer.value("cif"));
        assertEquals("200", customer.value("EmpresaID"));
        assertEquals("Customer", customer.value("NombreES"));

        LegacyBackupRow stock = rows.get("stock").getFirst();
        assertEquals("1", stock.value("AlmacenID"));
        assertEquals("A-1", stock.value("ArticuloID"));
        assertEquals("5.0000", stock.value("stock"));

        LegacyBackupRow ticket = rows.get("ticket").getFirst();
        assertEquals("300", ticket.value("DocumentoNo"));
        assertEquals("2026-08-11", ticket.value("Fecha"));
        assertEquals("first part\r\ncontinued", ticket.value("Observacion"));
        assertEquals("9.9900", ticket.value("Total"));
        assertEquals(2, ticket.physicalRows());
        assertFalse(rows.containsKey("opcion"));

        try (var files = Files.list(temporaryDirectory)) {
            assertEquals(List.of("migration-copy.BHB"),
                    files.map(path -> path.getFileName().toString()).sorted().toList());
        }
    }

    @Test
    void malformedRowErrorDoesNotExposePathEntryOrValue() throws Exception {
        Path archive = temporaryDirectory.resolve("private-source-name.BHB");
        createArchive(archive, Map.of(
                "STRU.XML", bytes("""
                        <Root><DBVersion>1</DBVersion>
                        <Table Name="ticket" CreateSQL="CREATE TABLE ticket (Total decimal(14,4), DocumentoNo bigint)"/>
                        </Root>
                        """),
                "ticket.dat", bytes("private-row-value\r\n")));

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> new LegacyArchiveTableReader().read(archive, Set.of("ticket"), ignored -> {
                }));

        assertFalse(exception.getMessage().contains("private-source-name"));
        assertFalse(exception.getMessage().contains("ticket.dat"));
        assertFalse(exception.getMessage().contains("private-row-value"));
    }

    @Test
    void rejectsArchiveChangedWithoutChangingItsSize() throws Exception {
        Path archive = temporaryDirectory.resolve("stable-size-copy.BHB");
        var entries = new LinkedHashMap<String, byte[]>();
        entries.put("STRU.XML", bytes("""
                <Root><DBVersion>1</DBVersion>
                <Table Name="ticket" CreateSQL="CREATE TABLE ticket (Total decimal(14,4), DocumentoNo bigint)"/>
                </Root>
                """));
        entries.put("ticket.dat", bytes("1,2.0000\r\n"));
        createArchive(archive, entries);
        long originalSize = Files.size(archive);
        byte originalFirstByte = Files.readAllBytes(archive)[0];

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> new LegacyArchiveTableReader().read(archive, Set.of("ticket"), ignored -> {
                    try (var channel = FileChannel.open(archive, StandardOpenOption.WRITE)) {
                        channel.write(ByteBuffer.wrap(new byte[]{(byte) (originalFirstByte ^ 1)}), 0);
                    } catch (IOException ioException) {
                        throw new IllegalStateException("No se pudo preparar la prueba");
                    }
                }));

        assertEquals(originalSize, Files.size(archive));
        assertEquals("La copia cambio durante la lectura", exception.getMessage());
    }

    @Test
    void consumerFailureDoesNotEchoTheRowValue() throws Exception {
        Path archive = temporaryDirectory.resolve("consumer-copy.BHB");
        createArchive(archive, Map.of(
                "STRU.XML", bytes("""
                        <Root><DBVersion>1</DBVersion>
                        <Table Name="ticket" CreateSQL="CREATE TABLE ticket (DocumentoNo varchar(40))"/>
                        </Root>
                        """),
                "ticket.dat", bytes("private-row-value\r\n")));

        IllegalArgumentException exception = assertThrows(
                IllegalArgumentException.class,
                () -> new LegacyArchiveTableReader().read(archive, Set.of("ticket"), row -> {
                    throw new IllegalArgumentException(row.value("DocumentoNo"));
                }));

        assertEquals("No se pudo procesar una fila permitida", exception.getMessage());
        assertFalse(exception.getMessage().contains("private-row-value"));
    }

    private static String schemaXml() {
        return """
                <Root><DBVersion>1</DBVersion>
                <Table Name="articulo" CreateSQL="CREATE TABLE articulo (NombreES varchar(255), ArticuloID varchar(20), PrecioDetalle decimal(12,4))"/>
                <Table Name="cliente" CreateSQL="CREATE TABLE cliente (NombreES varchar(60), EmpresaID bigint, CIF varchar(60))"/>
                <Table Name="stock" CreateSQL="CREATE TABLE stock (stock decimal(18,4), ArticuloID varchar(20), AlmacenID smallint)"/>
                <Table Name="ticket" CreateSQL="CREATE TABLE ticket (Total decimal(14,4), DocumentoNo bigint, Observacion varchar(2048), Fecha date)"/>
                </Root>
                """;
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }

    private static void createArchive(Path target, Map<String, byte[]> entries) throws IOException {
        try (var output = new SevenZOutputFile(target.toFile())) {
            for (var item : entries.entrySet()) {
                var entry = new SevenZArchiveEntry();
                entry.setName(item.getKey());
                entry.setSize(item.getValue().length);
                output.putArchiveEntry(entry);
                output.write(item.getValue());
                output.closeArchiveEntry();
            }
        }
    }
}
