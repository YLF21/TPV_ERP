package com.tpverp.tools.migration.backup;

import java.io.ByteArrayOutputStream;
import java.io.FilterOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.ProcessBuilder.Redirect;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

public final class ProcessExternalCommandRunner implements ExternalCommandRunner {

    private static final List<String> INHERITED_ENVIRONMENT_ALLOWLIST =
            List.of("SystemRoot", "WINDIR", "TEMP", "TMP");
    private static final Duration TERMINATION_GRACE = Duration.ofSeconds(3);

    @Override
    public CommandResult run(CommandRequest request) {
        var processBuilder = new ProcessBuilder(request.command());
        processBuilder.redirectError(Redirect.DISCARD);
        processBuilder.redirectOutput(
                request.outputMode() == OutputMode.DISCARD ? Redirect.DISCARD : Redirect.PIPE);
        Map<String, String> childEnvironment = processBuilder.environment();
        Map<String, String> safeEnvironment = sanitizedEnvironment(
                Map.copyOf(childEnvironment), request.environment());
        childEnvironment.clear();
        childEnvironment.putAll(safeEnvironment);

        Process process;
        try {
            process = processBuilder.start();
            process.getOutputStream().close();
        } catch (IOException exception) {
            throw new IllegalStateException("No se pudo ejecutar la herramienta PostgreSQL", exception);
        }

        ByteArrayOutputStream capture = request.outputMode() == OutputMode.CAPTURE
                ? new ByteArrayOutputStream()
                : null;
        OutputStream sink = request.outputMode() == OutputMode.STREAM
                ? request.standardOutput()
                : capture;
        AtomicLong outputBytes = new AtomicLong();
        AtomicReference<Throwable> copyFailure = new AtomicReference<>();
        Thread copier = null;
        InputStream processOutput = null;
        if (request.outputMode() != OutputMode.DISCARD) {
            processOutput = process.getInputStream();
            InputStream source = processOutput;
            OutputStream bounded = new BoundedOutputStream(
                    sink, request.maximumOutputBytes(), outputBytes);
            copier = Thread.ofVirtual().name("migration-command-output").start(() -> {
                try (source) {
                    source.transferTo(bounded);
                    bounded.flush();
                } catch (Throwable failure) {
                    copyFailure.compareAndSet(null, failure);
                }
            });
        }

        long deadline = deadline(request.timeout());
        try {
            while (!process.waitFor(100, TimeUnit.MILLISECONDS)) {
                if (copyFailure.get() != null) {
                    terminateTree(process);
                    joinCopier(copier, processOutput);
                    throw new IllegalStateException("No se pudo copiar la salida PostgreSQL");
                }
                if (System.nanoTime() >= deadline) {
                    terminateTree(process);
                    joinCopier(copier, processOutput);
                    throw new IllegalStateException("La herramienta PostgreSQL superó el timeout");
                }
            }
            joinCopier(copier, processOutput);
            if (copyFailure.get() != null) {
                throw new IllegalStateException("No se pudo copiar la salida PostgreSQL");
            }
            String captured = capture == null
                    ? ""
                    : capture.toString(StandardCharsets.UTF_8);
            return new CommandResult(process.exitValue(), captured, outputBytes.get());
        } catch (InterruptedException exception) {
            terminateTree(process);
            joinCopierUninterruptibly(copier, processOutput);
            Thread.currentThread().interrupt();
            throw new IllegalStateException("La herramienta PostgreSQL fue interrumpida", exception);
        } finally {
            if (process.isAlive()) {
                terminateTree(process);
            }
        }
    }

    static Map<String, String> sanitizedEnvironment(
            Map<String, String> inherited,
            Map<String, String> requested) {
        var safe = new LinkedHashMap<String, String>();
        for (String allowed : INHERITED_ENVIRONMENT_ALLOWLIST) {
            inherited.entrySet().stream()
                    .filter(entry -> entry.getKey().equalsIgnoreCase(allowed))
                    .findFirst()
                    .ifPresent(entry -> safe.put(entry.getKey(), entry.getValue()));
        }
        for (var entry : requested.entrySet()) {
            if (!"PGPASSWORD".equalsIgnoreCase(entry.getKey()) || entry.getValue() == null) {
                throw new IllegalArgumentException("El entorno externo contiene una variable no admitida");
            }
            removeIgnoreCase(safe, "PGPASSWORD");
            safe.put("PGPASSWORD", entry.getValue());
        }
        return Map.copyOf(safe);
    }

    private static long deadline(Duration timeout) {
        long now = System.nanoTime();
        try {
            return Math.addExact(now, timeout.toNanos());
        } catch (ArithmeticException exception) {
            return Long.MAX_VALUE;
        }
    }

    private static void joinCopier(Thread copier, InputStream processOutput)
            throws InterruptedException {
        if (copier == null) {
            return;
        }
        copier.join(TERMINATION_GRACE.toMillis());
        if (copier.isAlive()) {
            closeQuietly(processOutput);
            copier.join(TERMINATION_GRACE.toMillis());
        }
        if (copier.isAlive()) {
            throw new IllegalStateException("No se pudo cerrar el copiador PostgreSQL");
        }
    }

    private static void joinCopierUninterruptibly(Thread copier, InputStream processOutput) {
        boolean interrupted = false;
        while (copier != null && copier.isAlive()) {
            closeQuietly(processOutput);
            try {
                copier.join(100);
            } catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void terminateTree(Process process) {
        List<ProcessHandle> handles = new ArrayList<>(process.toHandle().descendants().toList());
        handles.add(process.toHandle());
        for (int index = handles.size() - 1; index >= 0; index--) {
            ProcessHandle handle = handles.get(index);
            if (handle.isAlive()) {
                handle.destroy();
            }
        }
        waitForTermination(handles, TERMINATION_GRACE);
        for (int index = handles.size() - 1; index >= 0; index--) {
            ProcessHandle handle = handles.get(index);
            if (handle.isAlive()) {
                handle.destroyForcibly();
            }
        }
        waitForTermination(handles, TERMINATION_GRACE);
        if (handles.stream().anyMatch(ProcessHandle::isAlive)) {
            throw new IllegalStateException("No se pudo terminar la herramienta PostgreSQL");
        }
    }

    private static void waitForTermination(List<ProcessHandle> handles, Duration timeout) {
        long deadline = deadline(timeout);
        boolean interrupted = false;
        while (handles.stream().anyMatch(ProcessHandle::isAlive)
                && System.nanoTime() < deadline) {
            try {
                Thread.sleep(20);
            } catch (InterruptedException exception) {
                interrupted = true;
            }
        }
        if (interrupted) {
            Thread.currentThread().interrupt();
        }
    }

    private static void closeQuietly(InputStream input) {
        if (input == null) {
            return;
        }
        try {
            input.close();
        } catch (IOException ignored) {
            // The process has already finished or is being terminated.
        }
    }

    private static void removeIgnoreCase(Map<String, String> environment, String key) {
        environment.keySet().removeIf(existing -> existing.equalsIgnoreCase(key));
    }

    private static final class BoundedOutputStream extends FilterOutputStream {

        private final long maximumBytes;
        private final AtomicLong written;

        private BoundedOutputStream(
                OutputStream delegate,
                long maximumBytes,
                AtomicLong written) {
            super(java.util.Objects.requireNonNull(delegate, "delegate"));
            this.maximumBytes = maximumBytes;
            this.written = written;
        }

        @Override
        public void write(int value) throws IOException {
            reserve(1);
            out.write(value);
        }

        @Override
        public void write(byte[] bytes, int offset, int length) throws IOException {
            java.util.Objects.checkFromIndexSize(offset, length, bytes.length);
            reserve(length);
            out.write(bytes, offset, length);
        }

        private void reserve(int bytes) throws IOException {
            long next;
            try {
                next = Math.addExact(written.get(), bytes);
            } catch (ArithmeticException exception) {
                throw new IOException("La salida PostgreSQL supera el límite", exception);
            }
            if (next > maximumBytes) {
                throw new IOException("La salida PostgreSQL supera el límite");
            }
            written.set(next);
        }
    }
}
