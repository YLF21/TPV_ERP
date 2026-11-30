package com.tpverp.tools.migration.backup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.tpverp.tools.migration.backup.ExternalCommandRunner.CommandRequest;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class ProcessExternalCommandRunnerTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void buildsTheChildEnvironmentFromAnAllowlistAndKeepsTheExactPassword() {
        Map<String, String> safe = ProcessExternalCommandRunner.sanitizedEnvironment(
                Map.of(
                        "SystemRoot", "C:\\Windows",
                        "TEMP", "C:\\Temp",
                        "PATH", "private-path",
                        "PGPASSWORD", "inherited-secret",
                        "TPV_DB_PASSWORD", "application-secret"),
                Map.of("PGPASSWORD", " password with spaces "));

        assertThat(safe)
                .containsEntry("SystemRoot", "C:\\Windows")
                .containsEntry("TEMP", "C:\\Temp")
                .containsEntry("PGPASSWORD", " password with spaces ")
                .doesNotContainKeys("PATH", "TPV_DB_PASSWORD");
        assertThat(safe.values()).doesNotContain("inherited-secret", "application-secret");
        assertThatThrownBy(() -> ProcessExternalCommandRunner.sanitizedEnvironment(
                Map.of(), Map.of("PGSERVICE", "unsafe")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void closesStdinAndCapturesOnlyBoundedOutput() {
        var runner = new ProcessExternalCommandRunner();
        var result = runner.run(CommandRequest.capture(
                javaCommand("stdin"),
                Map.of(),
                Duration.ofSeconds(5),
                32));

        assertThat(result.exitCode()).isZero();
        assertThat(result.capturedStandardOutput()).isEqualTo("closed");
        assertThat(result.outputBytes()).isEqualTo(6);

        assertThatThrownBy(() -> runner.run(CommandRequest.capture(
                javaCommand("bytes", "5"),
                Map.of(),
                Duration.ofSeconds(5),
                4))).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void timesOutTerminatesTheProcessTreeAndWaitsForItsChild() throws Exception {
        Path childPid = temporaryDirectory.resolve("child.pid");
        var runner = new ProcessExternalCommandRunner();

        assertThatThrownBy(() -> runner.run(CommandRequest.discard(
                javaCommand(
                        "tree",
                        childPid.toString(),
                        javaExecutable().toString(),
                        testClassPath()),
                Map.of(),
                Duration.ofMillis(300))))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("timeout");

        assertThat(Files.exists(childPid)).isTrue();
        long pid = Long.parseLong(Files.readString(childPid));
        assertThat(ProcessHandle.of(pid)).isEmpty();
    }

    private static List<String> javaCommand(String... arguments) {
        var command = new java.util.ArrayList<String>();
        command.add(javaExecutable().toString());
        command.add("-cp");
        command.add(testClassPath());
        command.add(ChildProcess.class.getName());
        command.addAll(List.of(arguments));
        return List.copyOf(command);
    }

    private static Path javaExecutable() {
        return Path.of(
                System.getProperty("java.home"),
                "bin",
                System.getProperty("os.name").toLowerCase().contains("win") ? "java.exe" : "java");
    }

    private static String testClassPath() {
        String separator = System.getProperty("path.separator");
        return Path.of("target", "test-classes").toAbsolutePath()
                + separator
                + Path.of("target", "classes").toAbsolutePath();
    }

    public static final class ChildProcess {

        private ChildProcess() {
        }

        public static void main(String[] args) throws Exception {
            switch (args[0]) {
                case "stdin" -> {
                    if (System.in.read() == -1) {
                        System.out.print("closed");
                    }
                }
                case "bytes" -> System.out.write("X".repeat(Integer.parseInt(args[1])).getBytes());
                case "sleep" -> Thread.sleep(30_000);
                case "tree" -> spawnChildAndWait(args);
                default -> throw new IllegalArgumentException("mode");
            }
        }

        private static void spawnChildAndWait(String[] args) throws IOException, InterruptedException {
            Process child = new ProcessBuilder(
                    args[2],
                    "-cp",
                    args[3],
                    ChildProcess.class.getName(),
                    "sleep").start();
            Files.writeString(Path.of(args[1]), Long.toString(child.pid()));
            Thread.sleep(30_000);
        }
    }
}
