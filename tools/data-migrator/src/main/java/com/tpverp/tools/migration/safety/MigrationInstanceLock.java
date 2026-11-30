package com.tpverp.tools.migration.safety;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.channels.OverlappingFileLockException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;

public final class MigrationInstanceLock implements AutoCloseable {

    private final FileChannel channel;
    private final FileLock lock;

    private MigrationInstanceLock(FileChannel channel, FileLock lock) {
        this.channel = channel;
        this.lock = lock;
    }

    public static MigrationInstanceLock acquire(Path lockDirectory) {
        FileChannel channel = null;
        try {
            Path directory = lockDirectory.toAbsolutePath().normalize();
            Files.createDirectories(directory);
            channel = FileChannel.open(
                    directory.resolve(".migration.lock"),
                    StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE);
            FileLock lock = channel.tryLock();
            if (lock == null) {
                closeQuietly(channel);
                throw new MigrationLockUnavailableException("Otra comprobación está en curso");
            }
            return new MigrationInstanceLock(channel, lock);
        } catch (OverlappingFileLockException exception) {
            closeQuietly(channel);
            throw new MigrationLockUnavailableException("Otra comprobación está en curso", exception);
        } catch (IOException exception) {
            closeQuietly(channel);
            throw new IllegalStateException("No se pudo obtener el bloqueo local", exception);
        }
    }

    @Override
    public void close() throws IOException {
        try {
            lock.release();
        } finally {
            channel.close();
        }
    }

    private static void closeQuietly(FileChannel channel) {
        if (channel == null) {
            return;
        }
        try {
            channel.close();
        } catch (IOException ignored) {
            // Closing is best effort after a failed acquisition.
        }
    }
}
