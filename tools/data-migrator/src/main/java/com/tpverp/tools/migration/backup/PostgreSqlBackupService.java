package com.tpverp.tools.migration.backup;

import com.tpverp.tools.migration.backup.ExternalCommandRunner.CommandRequest;
import com.tpverp.tools.migration.config.MigrationProperties;
import com.tpverp.tools.migration.preflight.PreflightReport;
import java.io.IOException;
import java.io.OutputStream;
import java.net.URI;
import java.net.URISyntaxException;
import java.net.URLDecoder;
import java.nio.ByteBuffer;
import java.nio.channels.Channels;
import java.nio.channels.FileChannel;
import java.nio.file.FileStore;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;
import java.util.regex.Pattern;

public final class PostgreSqlBackupService {

    static final long SAFETY_RESERVE_BYTES = 512L * 1024 * 1024;
    private static final long MAXIMUM_VERSION_OUTPUT_BYTES = 4 * 1024;
    private static final byte[] CUSTOM_ARCHIVE_MAGIC = {'P', 'G', 'D', 'M', 'P'};
    private static final Pattern BACKUP_TOKEN = Pattern.compile("[0-9a-f]{32}");
    private static final Pattern POSTGRESQL_VERSION =
            Pattern.compile("\\(PostgreSQL\\)\\s+(\\d+)(?:\\.\\d+)*");
    private static final Set<String> SAFE_SSL_MODES =
            Set.of("disable", "allow", "prefer", "require", "verify-ca", "verify-full");
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MigrationProperties properties;
    private final ExternalCommandRunner commands;
    private final Clock clock;
    private final Supplier<String> backupTokens;
    private final BackupPublisher publisher;

    public PostgreSqlBackupService(
            MigrationProperties properties,
            ExternalCommandRunner commands) {
        this(
                properties,
                commands,
                Clock.systemUTC(),
                PostgreSqlBackupService::randomToken,
                BackupPublisher.hardLinkCreateNew());
    }

    PostgreSqlBackupService(
            MigrationProperties properties,
            ExternalCommandRunner commands,
            Clock clock,
            Supplier<String> backupTokens) {
        this(properties, commands, clock, backupTokens, BackupPublisher.hardLinkCreateNew());
    }

    PostgreSqlBackupService(
            MigrationProperties properties,
            ExternalCommandRunner commands,
            Clock clock,
            Supplier<String> backupTokens,
            BackupPublisher publisher) {
        this.properties = properties;
        this.commands = commands;
        this.clock = clock;
        this.backupTokens = backupTokens;
        this.publisher = publisher;
    }

    public BackupManifest create(
            Path source,
            Path requestedDirectory,
            long databaseBytes,
            int serverVersionNumber,
            String snapshot,
            PreflightReport preflight) {
        if (preflight == null || !preflight.accepted()) {
            throw new BackupException("BACKUP_PREFLIGHT_REJECTED", "El preflight no permite crear el backup", null);
        }
        Path directory = checked("BACKUP_DIRECTORY_INVALID", () -> validateDirectory(source, requestedDirectory));
        long maximumDumpBytes = checked("BACKUP_DATABASE_SIZE_INVALID", () -> maximumDumpBytes(databaseBytes));
        long requiredFreeBytes = checked("BACKUP_DATABASE_SIZE_INVALID", () -> requiredFreeBytes(databaseBytes));
        checked("BACKUP_FREE_SPACE_CHECK_FAILED", () -> { ensureFreeSpace(directory, requiredFreeBytes); return null; });

        Path dumpExecutable = checked("BACKUP_PG_DUMP_EXECUTABLE_INVALID", () -> validateExecutable(
                properties.getPgDumpCommand(), "pg_dump.exe"));
        Path restoreExecutable = checked("BACKUP_PG_RESTORE_EXECUTABLE_INVALID", () -> validateExecutable(
                properties.getPgRestoreCommand(), "pg_restore.exe"));
        Duration commandTimeout = checked("BACKUP_CONFIGURATION_INVALID", () -> requiredTimeout(properties.getPgCommandTimeout()));
        String dsn = checked("BACKUP_CONNECTION_OPTIONS_INVALID", () -> libpqDsn(required(properties.getDatabase().getUrl(), "URL PostgreSQL")));
        String username = checked("BACKUP_CONFIGURATION_INVALID", () -> required(properties.getDatabase().getUsername(), "usuario PostgreSQL"));
        String password = checked("BACKUP_CONFIGURATION_INVALID", () -> requiredSecret(properties.getDatabase().getPassword()));
        String exportedSnapshot = checked("BACKUP_SNAPSHOT_REQUIRED", () -> required(snapshot, "snapshot PostgreSQL"));
        int serverMajor = checked("BACKUP_SERVER_VERSION_INVALID", () -> serverMajor(serverVersionNumber));
        int dumpMajor = checked("BACKUP_PG_DUMP_VERSION_CHECK_FAILED", () -> toolMajor(dumpExecutable, commandTimeout));
        int restoreMajor = checked("BACKUP_PG_RESTORE_VERSION_CHECK_FAILED", () -> toolMajor(restoreExecutable, commandTimeout));
        if (dumpMajor != serverMajor || restoreMajor != serverMajor) {
            throw new BackupException("BACKUP_TOOL_VERSION_MISMATCH", "Las herramientas PostgreSQL no coinciden con el servidor", null);
        }
        checked("BACKUP_VOLUME_PUBLICATION_UNSUPPORTED", () -> { ensureHardLinkSupport(directory); return null; });

        String backupToken = backupToken(backupTokens.get());
        Path finalBackup = directory.resolve("migracion-datos-" + backupToken + ".dump");
        Path partialBackup = directory.resolve(".migracion-datos-" + backupToken + ".dump.partial");
        StagingFile staging = null;
        BackupManifest manifest = null;
        boolean published = false;
        try {
            staging = StagingFile.create(partialBackup);
            OutputStream dumpOutput = staging.output();
            var dumpResult = commands.run(CommandRequest.stream(
                    List.of(
                            dumpExecutable.toString(),
                            "--format=custom",
                            "--no-password",
                            "--snapshot=" + exportedSnapshot,
                            "--dbname=" + dsn,
                            "--username=" + username),
                    Map.of("PGPASSWORD", password),
                    commandTimeout,
                    dumpOutput,
                    maximumDumpBytes));
            if (dumpResult.exitCode() != 0) {
                throw new BackupException("BACKUP_DUMP_FAILED", "pg_dump no pudo crear el backup", null);
            }
            staging.forceAndVerify();
            validateArchiveFile(staging);
            staging.verifyIdentity();
            var restoreResult = commands.run(CommandRequest.discard(
                    List.of(restoreExecutable.toString(), "--list", partialBackup.toString()),
                    Map.of(),
                    commandTimeout));
            if (restoreResult.exitCode() != 0) {
                throw new BackupException("BACKUP_ARCHIVE_CATALOG_UNREADABLE", "pg_restore no pudo leer el catálogo del backup", null);
            }
            staging.verifyIdentity();
            Digest digest = staging.sha256();
            staging.verifyIdentity();
            manifest = new BackupManifest(
                    1,
                    "Migración de datos",
                    backupToken,
                    Instant.now(clock).toString(),
                    "PG_DUMP_CUSTOM",
                    serverMajor,
                    dumpMajor,
                    restoreMajor,
                    databaseBytes,
                    requiredFreeBytes,
                    digest.bytes(),
                    digest.sha256(),
                    "ARCHIVE_CATALOG_READABLE",
                    false,
                    preflight);
            publisher.publish(partialBackup, finalBackup);
            published = true;
            staging.verifyPublished(finalBackup);
            staging.cleanupAfterPublication(finalBackup);
            staging.close();
            return manifest;
        } catch (Exception exception) {
            if (published) {
                cleanupAfterPublication(staging, finalBackup, exception);
                if (exception instanceof PostBackupFailureException postBackupFailure) {
                    throw postBackupFailure;
                }
                throw new PostBackupFailureException(manifest, exception);
            }
            cleanupBeforePublication(staging, exception);
            if (exception instanceof BackupException backupException) {
                throw backupException;
            }
            throw new BackupException("No se pudo preparar el backup PostgreSQL", exception);
        }
    }

    static long maximumDumpBytes(long databaseBytes) {
        if (databaseBytes < 0) {
            throw new BackupException("PostgreSQL no devolvió un tamaño de base de datos válido");
        }
        try {
            long quarter = Math.addExact(databaseBytes, 3) / 4;
            return Math.addExact(databaseBytes, quarter);
        } catch (ArithmeticException exception) {
            throw new BackupException("El tamaño requerido para el backup no es representable", exception);
        }
    }

    static long requiredFreeBytes(long databaseBytes) {
        try {
            return Math.addExact(maximumDumpBytes(databaseBytes), SAFETY_RESERVE_BYTES);
        } catch (ArithmeticException exception) {
            throw new BackupException("El tamaño requerido para el backup no es representable", exception);
        }
    }

    private int toolMajor(Path executable, Duration timeout) {
        var result = commands.run(CommandRequest.capture(
                List.of(executable.toString(), "--version"),
                Map.of(),
                timeout,
                MAXIMUM_VERSION_OUTPUT_BYTES));
        if (result.exitCode() != 0) {
            if (result.exitCode() == (int) 0xC0000135L) {
                String tool = executable.getFileName().toString().equalsIgnoreCase("pg_dump.exe") ? "PG_DUMP" : "PG_RESTORE";
                throw new BackupException("BACKUP_" + tool + "_DEPENDENCY_MISSING", "Falta una dependencia de la herramienta PostgreSQL", null);
            }
            throw new BackupException("No se pudo validar una herramienta PostgreSQL");
        }
        var matcher = POSTGRESQL_VERSION.matcher(result.capturedStandardOutput());
        if (!matcher.find()) {
            throw new BackupException("La versión de la herramienta PostgreSQL no es válida");
        }
        try {
            return Integer.parseInt(matcher.group(1));
        } catch (NumberFormatException exception) {
            throw new BackupException("La versión de la herramienta PostgreSQL no es válida", exception);
        }
    }

    private static int serverMajor(int serverVersionNumber) {
        if (serverVersionNumber < 10_000) {
            throw new BackupException("PostgreSQL no devolvió una versión de servidor válida");
        }
        return serverVersionNumber / 10_000;
    }

    private static Path validateDirectory(Path source, Path requestedDirectory) {
        if (source == null || requestedDirectory == null) {
            throw new BackupException("La copia y el directorio de backup son obligatorios");
        }
        try {
            Path directory = requestedDirectory.toAbsolutePath().normalize();
            rejectIndirectPath(directory);
            BasicFileAttributes attributes = Files.readAttributes(
                    directory,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isDirectory() || attributes.isSymbolicLink() || attributes.isOther()) {
                throw new BackupException("El directorio de backup no es un directorio real");
            }
            Path realDirectory = directory.toRealPath(LinkOption.NOFOLLOW_LINKS);
            Path realSource = source.toRealPath();
            if (realDirectory.startsWith(realSource)) {
                throw new BackupException("El directorio de backup no puede estar dentro de la copia");
            }
            if (!Files.isWritable(realDirectory)) {
                throw new BackupException("El directorio de backup no permite escritura");
            }
            Path probe = Files.createTempFile(realDirectory, ".migration-write-probe-", ".tmp");
            Files.delete(probe);
            return realDirectory;
        } catch (BackupException exception) {
            throw exception;
        } catch (IOException exception) {
            throw new BackupException("El directorio de backup no es válido", exception);
        }
    }

    private static Path validateExecutable(String configured, String expectedName) {
        String raw = required(configured, "ruta de " + expectedName);
        try {
            Path path = Path.of(raw);
            if (!path.isAbsolute()) {
                throw new BackupException("La herramienta PostgreSQL requiere una ruta absoluta");
            }
            path = path.normalize();
            rejectIndirectPath(path);
            BasicFileAttributes attributes = Files.readAttributes(
                    path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            if (!attributes.isRegularFile()
                    || attributes.isSymbolicLink()
                    || attributes.isOther()
                    || path.getFileName() == null
                    || !expectedName.equalsIgnoreCase(path.getFileName().toString())) {
                throw new BackupException("La herramienta PostgreSQL configurada no es válida");
            }
            return path.toRealPath(LinkOption.NOFOLLOW_LINKS);
        } catch (BackupException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BackupException("La herramienta PostgreSQL configurada no es válida", exception);
        }
    }

    private static void rejectIndirectPath(Path path) throws IOException {
        Path current = path.getRoot();
        for (Path part : path) {
            current = current == null ? part : current.resolve(part);
            if (!Files.exists(current, LinkOption.NOFOLLOW_LINKS)) {
                continue;
            }
            BasicFileAttributes attributes = Files.readAttributes(
                    current,
                    BasicFileAttributes.class,
                    LinkOption.NOFOLLOW_LINKS);
            if (attributes.isSymbolicLink() || attributes.isOther()) {
                throw new BackupException("La ruta no admite enlaces indirectos");
            }
        }
    }

    private static void ensureFreeSpace(Path directory, long requiredBytes) {
        try {
            long available = Files.getFileStore(directory).getUsableSpace();
            if (available < requiredBytes) {
                throw new BackupException("BACKUP_SPACE_INSUFFICIENT", "No hay espacio suficiente para crear el backup", null);
            }
        } catch (IOException exception) {
            throw new BackupException("No se pudo comprobar el espacio para el backup", exception);
        }
    }

    private static <T> T checked(String code, Supplier<T> action) {
        try { return action.get(); }
        catch (BackupException exception) {
            if (!"BACKUP_PREPARATION_FAILED".equals(exception.code())) throw exception;
            throw new BackupException(code, exception.getMessage(), exception);
        } catch (RuntimeException exception) {
            throw new BackupException(code, "No se pudo completar la comprobación del backup", exception);
        }
    }

    private static void ensureHardLinkSupport(Path directory) {
        Path source = null;
        Path link = null;
        try {
            source = Files.createTempFile(directory, ".migration-link-probe-", ".tmp");
            link = source.resolveSibling(source.getFileName() + ".link");
            Files.createLink(link, source);
            if (!Files.isSameFile(source, link)) {
                throw new BackupException("El volumen no garantiza publicación segura");
            }
            Files.delete(link);
            link = null;
            Files.delete(source);
            source = null;
        } catch (BackupException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new BackupException("El volumen no admite publicación segura", exception);
        } finally {
            deleteProbe(link);
            deleteProbe(source);
        }
    }

    private static String libpqDsn(String jdbcUrl) {
        if (!jdbcUrl.startsWith("jdbc:postgresql://")) {
            throw new BackupException("La URL PostgreSQL no es compatible con pg_dump");
        }
        try {
            URI parsed = new URI(jdbcUrl.substring("jdbc:".length()));
            if (!"postgresql".equalsIgnoreCase(parsed.getScheme())
                    || parsed.getHost() == null
                    || parsed.getRawPath() == null
                    || parsed.getRawPath().length() <= 1
                    || parsed.getRawUserInfo() != null
                    || parsed.getFragment() != null
                    || parsed.getPort() > 65_535) {
                throw new BackupException("La URL PostgreSQL no es compatible con pg_dump");
            }
            String safeQuery = safeLibpqQuery(parsed.getRawQuery());
            String host = parsed.getHost();
            if (host.contains(":") && !host.startsWith("[")) {
                host = "[" + host + "]";
            }
            StringBuilder dsn = new StringBuilder("postgresql://").append(host);
            if (parsed.getPort() >= 0) {
                dsn.append(':').append(parsed.getPort());
            }
            dsn.append(parsed.getRawPath());
            if (!safeQuery.isEmpty()) {
                dsn.append('?').append(safeQuery);
            }
            return dsn.toString();
        } catch (BackupException exception) {
            throw exception;
        } catch (URISyntaxException exception) {
            throw new BackupException("La URL PostgreSQL no es compatible con pg_dump", exception);
        }
    }

    private static String safeLibpqQuery(String rawQuery) {
        if (rawQuery == null || rawQuery.isBlank()) {
            return "";
        }
        String sslMode = null;
        for (String rawParameter : rawQuery.split("&", -1)) {
            String[] parts = rawParameter.split("=", 2);
            if (parts.length != 2) {
                throw new BackupException("La URL PostgreSQL contiene parámetros no admitidos");
            }
            String key = percentDecode(parts[0]).toLowerCase(Locale.ROOT);
            String value = percentDecode(parts[1]).toLowerCase(Locale.ROOT);
            if (!"sslmode".equals(key) || sslMode != null || !SAFE_SSL_MODES.contains(value)) {
                throw new BackupException("La URL PostgreSQL contiene parámetros no admitidos");
            }
            sslMode = value;
        }
        return sslMode == null ? "" : "sslmode=" + sslMode;
    }

    private static String percentDecode(String value) {
        try {
            return URLDecoder.decode(value, java.nio.charset.StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new BackupException("La URL PostgreSQL contiene parámetros no admitidos", exception);
        }
    }

    private static void validateArchiveFile(StagingFile staging) throws IOException {
        if (staging.size() <= CUSTOM_ARCHIVE_MAGIC.length) {
            throw new BackupException("pg_dump no creó un backup válido");
        }
        ByteBuffer magic = ByteBuffer.allocate(CUSTOM_ARCHIVE_MAGIC.length);
        int read = staging.read(magic, 0);
        if (read != CUSTOM_ARCHIVE_MAGIC.length
                || !java.util.Arrays.equals(magic.array(), CUSTOM_ARCHIVE_MAGIC)) {
            throw new BackupException("El backup no tiene formato custom de PostgreSQL");
        }
    }

    private static String backupToken(String candidate) {
        if (candidate == null || !BACKUP_TOKEN.matcher(candidate).matches()) {
            throw new BackupException("No se pudo generar el identificador seguro del backup");
        }
        return candidate;
    }

    private static String randomToken() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    private static Duration requiredTimeout(Duration timeout) {
        if (timeout == null || timeout.isZero() || timeout.isNegative()) {
            throw new BackupException("El timeout PostgreSQL no es válido");
        }
        return timeout;
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new BackupException("Falta " + field);
        }
        return value.trim();
    }

    private static String requiredSecret(String password) {
        if (password == null || password.isBlank()) {
            throw new BackupException("Falta la contraseña PostgreSQL");
        }
        return password;
    }

    private static void cleanupBeforePublication(StagingFile staging, Exception failure) {
        if (staging == null) {
            return;
        }
        try {
            staging.cleanupBeforePublication();
        } catch (Exception cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
        try {
            staging.close();
        } catch (Exception cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    private static void cleanupAfterPublication(
            StagingFile staging,
            Path finalBackup,
            Exception failure) {
        if (staging == null) {
            return;
        }
        try {
            staging.cleanupAfterPublication(finalBackup);
        } catch (Exception cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
        try {
            staging.close();
        } catch (Exception cleanupFailure) {
            failure.addSuppressed(cleanupFailure);
        }
    }

    private static void deleteProbe(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (IOException exception) {
            throw new BackupException("No se pudo limpiar la comprobación del volumen", exception);
        }
    }

    private record Digest(long bytes, String sha256) {
    }

    private static final class StagingFile implements AutoCloseable {

        private final Path path;
        private final Path identityAnchor;
        private final FileChannel channel;
        private final Object fileKey;
        private final FileStore fileStore;
        private boolean closed;

        private StagingFile(
                Path path,
                Path identityAnchor,
                FileChannel channel,
                Object fileKey,
                FileStore fileStore) {
            this.path = path;
            this.identityAnchor = identityAnchor;
            this.channel = channel;
            this.fileKey = fileKey;
            this.fileStore = fileStore;
        }

        static StagingFile create(Path path) throws IOException {
            FileChannel channel = null;
            BasicFileAttributes createdAttributes = null;
            boolean anchorCreated = false;
            Path identityAnchor = path.resolveSibling(path.getFileName() + ".identity");
            try {
                channel = FileChannel.open(
                        path,
                        StandardOpenOption.CREATE_NEW,
                        StandardOpenOption.READ,
                        StandardOpenOption.WRITE,
                        LinkOption.NOFOLLOW_LINKS);
                BasicFileAttributes attributes = attributes(path);
                if (!attributes.isRegularFile()
                        || attributes.isSymbolicLink()
                        || attributes.isOther()) {
                    throw new IOException("El staging no ofrece identidad verificable");
                }
                createdAttributes = attributes;
                Files.createLink(identityAnchor, path);
                anchorCreated = true;
                if (!Files.isSameFile(identityAnchor, path)) {
                    throw new IOException("El staging no ofrece identidad verificable");
                }
                return new StagingFile(
                        path,
                        identityAnchor,
                        channel,
                        attributes.fileKey(),
                        Files.getFileStore(path));
            } catch (IOException | RuntimeException exception) {
                if (channel != null) {
                    try {
                        channel.close();
                    } catch (IOException closeFailure) {
                        exception.addSuppressed(closeFailure);
                    }
                }
                // CREATE_NEW/createLink can fail because another operation owns the path.
                // Never remove an existing file, or a replacement whose identity is unknown.
                cleanupFailedCreation(path, identityAnchor, createdAttributes, anchorCreated, exception);
                throw exception;
            }
        }

        private static void cleanupFailedCreation(
                Path path,
                Path identityAnchor,
                BasicFileAttributes createdAttributes,
                boolean anchorCreated,
                Exception failure) {
            if (createdAttributes == null) {
                return;
            }
            Object createdKey = createdAttributes.fileKey();
            try {
                BasicFileAttributes current = attributes(path);
                boolean sameKey = createdKey != null && createdKey.equals(current.fileKey());
                boolean sameAnchor = anchorCreated && Files.isSameFile(identityAnchor, path);
                if (!current.isRegularFile() || current.isSymbolicLink() || current.isOther()
                        || !(sameKey || (createdKey == null && sameAnchor))) {
                    throw new IOException("No se puede limpiar un staging de identidad desconocida");
                }
                // Check the anchor before deleting either name, while both still exist.
                if (anchorCreated && !Files.isSameFile(identityAnchor, path)) {
                    throw new IOException("El anclaje de identidad del staging cambió");
                }
                Files.delete(path);
                if (anchorCreated) {
                    Files.delete(identityAnchor);
                }
            } catch (IOException cleanupFailure) {
                failure.addSuppressed(cleanupFailure);
            }
        }

        OutputStream output() {
            ensureOpen();
            return Channels.newOutputStream(channel);
        }

        void forceAndVerify() throws IOException {
            ensureOpen();
            channel.force(true);
            verifyIdentity();
        }

        long size() throws IOException {
            ensureOpen();
            verifyIdentity();
            long channelSize = channel.size();
            long pathSize = attributes(path).size();
            if (channelSize != pathSize) {
                throw new IOException("El staging cambió durante la preparación");
            }
            return channelSize;
        }

        int read(ByteBuffer buffer, long position) throws IOException {
            ensureOpen();
            return channel.read(buffer, position);
        }

        Digest sha256() throws IOException, NoSuchAlgorithmException {
            ensureOpen();
            verifyIdentity();
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            ByteBuffer buffer = ByteBuffer.allocate(64 * 1024);
            long bytes = 0;
            long position = 0;
            while (true) {
                buffer.clear();
                int read = channel.read(buffer, position);
                if (read < 0) {
                    break;
                }
                if (read == 0) {
                    if (position >= channel.size()) {
                        break;
                    }
                    continue;
                }
                digest.update(buffer.array(), 0, read);
                position = Math.addExact(position, read);
                bytes = Math.addExact(bytes, read);
            }
            if (bytes != size()) {
                throw new IOException("El staging cambió durante el cálculo SHA-256");
            }
            verifyIdentity();
            return new Digest(bytes, HexFormat.of().withUpperCase().formatHex(digest.digest()));
        }

        void verifyIdentity() throws IOException {
            ensureOpen();
            verify(path);
        }

        void verifyPublished(Path destination) throws IOException {
            ensureOpen();
            verify(path);
            verify(destination);
            if (!Files.isSameFile(path, destination)) {
                throw new IOException("La publicación no conserva la identidad del backup");
            }
        }

        void cleanupBeforePublication() throws IOException {
            if (!Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                throw new IOException("El staging propio ya no existe");
            }
            verifyIdentity();
            Files.delete(path);
            Files.delete(identityAnchor);
        }

        void cleanupAfterPublication(Path destination) throws IOException {
            verify(destination);
            IOException failure = null;
            if (Files.exists(path, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    verify(path);
                    Files.delete(path);
                } catch (IOException exception) {
                    failure = exception;
                }
            }
            try {
                if (!Files.isSameFile(identityAnchor, destination)) {
                    throw new IOException("El anclaje de identidad del staging cambió");
                }
                Files.delete(identityAnchor);
            } catch (IOException exception) {
                if (failure == null) {
                    failure = exception;
                } else {
                    failure.addSuppressed(exception);
                }
            }
            if (failure != null) {
                throw failure;
            }
        }

        private void verify(Path candidate) throws IOException {
            BasicFileAttributes attributes = attributes(candidate);
            if (!attributes.isRegularFile()
                    || attributes.isSymbolicLink()
                    || attributes.isOther()
                    || (fileKey != null && !fileKey.equals(attributes.fileKey()))
                    || !fileStore.equals(Files.getFileStore(candidate))
                    || !Files.isSameFile(identityAnchor, candidate)) {
                throw new IOException("El staging cambió durante la preparación");
            }
        }

        @Override
        public void close() throws IOException {
            if (!closed) {
                closed = true;
                channel.close();
            }
        }

        private void ensureOpen() {
            if (closed) {
                throw new IllegalStateException("El staging ya está cerrado");
            }
        }

        private static BasicFileAttributes attributes(Path path) throws IOException {
            return Files.readAttributes(
                    path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
        }
    }
}
