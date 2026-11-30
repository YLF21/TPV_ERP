package com.tpverp.tools.migration.backup;

import java.io.OutputStream;
import java.time.Duration;
import java.util.List;
import java.util.Map;

public interface ExternalCommandRunner {

    CommandResult run(CommandRequest request);

    enum OutputMode {
        DISCARD,
        CAPTURE,
        STREAM
    }

    record CommandRequest(
            List<String> command,
            Map<String, String> environment,
            Duration timeout,
            OutputMode outputMode,
            OutputStream standardOutput,
            long maximumOutputBytes) {

        public CommandRequest {
            command = List.copyOf(command);
            environment = Map.copyOf(environment);
            if (command.isEmpty() || command.stream().anyMatch(value -> value == null || value.isBlank())) {
                throw new IllegalArgumentException("El comando externo no es válido");
            }
            if (timeout == null || timeout.isZero() || timeout.isNegative()) {
                throw new IllegalArgumentException("El timeout externo no es válido");
            }
            if (outputMode == null
                    || (outputMode == OutputMode.STREAM) != (standardOutput != null)
                    || (outputMode == OutputMode.DISCARD && maximumOutputBytes != 0)
                    || (outputMode != OutputMode.DISCARD && maximumOutputBytes <= 0)) {
                throw new IllegalArgumentException("La salida externa no es válida");
            }
        }

        public static CommandRequest discard(
                List<String> command,
                Map<String, String> environment,
                Duration timeout) {
            return new CommandRequest(
                    command, environment, timeout, OutputMode.DISCARD, null, 0);
        }

        public static CommandRequest capture(
                List<String> command,
                Map<String, String> environment,
                Duration timeout,
                long maximumOutputBytes) {
            return new CommandRequest(
                    command, environment, timeout, OutputMode.CAPTURE, null, maximumOutputBytes);
        }

        public static CommandRequest stream(
                List<String> command,
                Map<String, String> environment,
                Duration timeout,
                OutputStream standardOutput,
                long maximumOutputBytes) {
            return new CommandRequest(
                    command,
                    environment,
                    timeout,
                    OutputMode.STREAM,
                    java.util.Objects.requireNonNull(standardOutput, "standardOutput"),
                    maximumOutputBytes);
        }
    }

    record CommandResult(int exitCode, String capturedStandardOutput, long outputBytes) {

        public CommandResult {
            capturedStandardOutput = capturedStandardOutput == null ? "" : capturedStandardOutput;
        }
    }
}
