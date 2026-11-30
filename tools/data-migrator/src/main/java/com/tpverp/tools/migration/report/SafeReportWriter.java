package com.tpverp.tools.migration.report;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.Locale;
import tools.jackson.databind.ObjectMapper;

public final class SafeReportWriter {

    private final ObjectMapper mapper;

    public SafeReportWriter(ObjectMapper mapper) {
        this.mapper = mapper;
    }

    public PreparedDestination prevalidate(
            Path source,
            Path output,
            Path forbiddenBackupDirectory) {
        if (output == null) {
            return new PreparedDestination(source, null, null);
        }
        return validate(source, output, forbiddenBackupDirectory, true);
    }

    public void write(Object report, Path source, Path output, PrintStream console) throws Exception {
        write(report, prevalidate(source, output, null), console);
    }

    public void write(
            Object report,
            PreparedDestination prepared,
            PrintStream console) throws Exception {
        byte[] json = mapper.writerWithDefaultPrettyPrinter().writeValueAsBytes(report);
        if (prepared.destination() == null) {
            console.write(json);
            console.println();
            ensureConsole(console);
            return;
        }
        PreparedDestination current = validate(
                prepared.source(),
                prepared.destination(),
                prepared.forbiddenBackupDirectory(),
                false);
        Path destination = current.destination();
        Path temporary = Files.createTempFile(
                destination.getParent(), ".migration-report-", ".json");
        Exception failure = null;
        try {
            try (FileChannel channel = FileChannel.open(
                    temporary,
                    StandardOpenOption.WRITE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer = ByteBuffer.wrap(json);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            Files.createLink(destination, temporary);
            if (!Files.isSameFile(destination, temporary)) {
                throw new IOException("El informe publicado no conserva su identidad");
            }
            Files.delete(temporary);
            temporary = null;
            console.println("Informe creado.");
            ensureConsole(console);
        } catch (Exception exception) {
            failure = exception;
            throw exception;
        } finally {
            if (temporary != null) {
                try {
                    Files.deleteIfExists(temporary);
                } catch (IOException cleanupFailure) {
                    if (failure != null) {
                        failure.addSuppressed(cleanupFailure);
                    } else {
                        throw cleanupFailure;
                    }
                }
            }
        }
    }

    private static PreparedDestination validate(
            Path source,
            Path requestedOutput,
            Path forbiddenBackupDirectory,
            boolean probeWrite) {
        if (source == null || requestedOutput == null) {
            throw new IllegalArgumentException("La copia y el informe son obligatorios");
        }
        try {
            Path sourcePath = source.toAbsolutePath().normalize();
            Path destination = requestedOutput.toAbsolutePath().normalize();
            String fileName = destination.getFileName() == null
                    ? ""
                    : destination.getFileName().toString().toLowerCase(Locale.ROOT);
            if (fileName.endsWith(".dump") || fileName.endsWith(".partial")) {
                throw new IllegalArgumentException("La extensión del informe no está permitida");
            }
            if (sourcePath.equals(destination)) {
                throw new IllegalArgumentException("El informe no puede sustituir la copia seleccionada");
            }
            if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
                throw new IllegalArgumentException("El destino del informe ya existe");
            }
            Path parent = destination.getParent();
            if (parent == null) {
                throw new IllegalArgumentException("El directorio del informe no existe");
            }
            rejectIndirectPath(parent);
            BasicFileAttributes attributes = Files.readAttributes(
                    parent, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory()
                    || attributes.isSymbolicLink()
                    || attributes.isOther()
                    || !Files.isWritable(parent)) {
                throw new IllegalArgumentException("El directorio del informe no es válido");
            }
            Path realParent = parent.toRealPath(LinkOption.NOFOLLOW_LINKS);
            if (forbiddenBackupDirectory != null) {
                Path backupRoot = forbiddenBackupDirectory.toRealPath();
                if (realParent.startsWith(backupRoot)) {
                    throw new IllegalArgumentException(
                            "El informe no puede escribirse dentro del directorio de backup");
                }
            }
            if (probeWrite) {
                Path probe = Files.createTempFile(realParent, ".migration-report-probe-", ".tmp");
                Files.delete(probe);
            }
            return new PreparedDestination(
                    sourcePath,
                    realParent.resolve(destination.getFileName()),
                    forbiddenBackupDirectory);
        } catch (IllegalArgumentException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new IllegalArgumentException("El destino del informe no es válido", exception);
        }
    }

    private static void rejectIndirectPath(Path path) throws IOException {
        Path current = path.getRoot();
        for (Path part : path) {
            current = current == null ? part : current.resolve(part);
            BasicFileAttributes attributes = Files.readAttributes(
                    current, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new IllegalArgumentException("El directorio del informe no admite enlaces indirectos");
            }
        }
    }

    private static void ensureConsole(PrintStream console) throws IOException {
        if (console.checkError()) {
            throw new IOException("No se pudo escribir el informe en la salida indicada");
        }
    }

    public record PreparedDestination(
            Path source,
            Path destination,
            Path forbiddenBackupDirectory) {
    }
}
