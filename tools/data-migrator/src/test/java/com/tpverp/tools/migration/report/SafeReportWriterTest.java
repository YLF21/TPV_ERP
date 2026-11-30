package com.tpverp.tools.migration.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class SafeReportWriterTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void neverPrintsTheOutputPathAndWritesAtomically() throws Exception {
        Path source = temporaryDirectory.resolve("private-source-name.dat");
        Files.writeString(source, "source");
        Path output = temporaryDirectory.resolve("private-report-name.json");
        var console = new ByteArrayOutputStream();
        var writer = new SafeReportWriter(JsonMapper.builder().build());

        writer.write(
                Map.of("sourceLabel", "Migración de datos"),
                source,
                output,
                new PrintStream(console, true, StandardCharsets.UTF_8));

        assertThat(Files.readString(output)).contains("Migración de datos");
        assertThat(console.toString(StandardCharsets.UTF_8))
                .isEqualToNormalizingNewlines("Informe creado.\n")
                .doesNotContain("private-report-name", temporaryDirectory.toString());
    }

    @Test
    void refusesToOverwriteTheSelectedSource() throws Exception {
        Path source = temporaryDirectory.resolve("source.dat");
        Files.writeString(source, "source");
        var writer = new SafeReportWriter(JsonMapper.builder().build());

        assertThatThrownBy(() -> writer.write(
                Map.of("result", "safe"),
                source,
                source,
                System.out)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.readString(source)).isEqualTo("source");
    }

    @Test
    void refusesAnExistingAliasOfTheSelectedSource() throws Exception {
        Path source = temporaryDirectory.resolve("source.dat");
        Path alias = temporaryDirectory.resolve("source-alias.json");
        Files.writeString(source, "source");
        try {
            Files.createLink(alias, source);
        } catch (IOException | UnsupportedOperationException exception) {
            Assumptions.abort("El sistema de archivos no permite probar enlaces físicos");
        }
        var writer = new SafeReportWriter(JsonMapper.builder().build());

        assertThatThrownBy(() -> writer.write(
                Map.of("result", "safe"),
                source,
                alias,
                System.out)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.readString(source)).isEqualTo("source");
    }

    @Test
    void refusesASymbolicDestination() throws Exception {
        Path source = temporaryDirectory.resolve("source.dat");
        Path existingReport = temporaryDirectory.resolve("existing-report.json");
        Path symbolicDestination = temporaryDirectory.resolve("symbolic-report.json");
        Files.writeString(source, "source");
        Files.writeString(existingReport, "existing");
        try {
            Files.createSymbolicLink(symbolicDestination, existingReport);
        } catch (IOException | UnsupportedOperationException exception) {
            Assumptions.abort("El sistema de archivos no permite probar enlaces simbólicos");
        }
        var writer = new SafeReportWriter(JsonMapper.builder().build());

        assertThatThrownBy(() -> writer.write(
                Map.of("result", "safe"),
                source,
                symbolicDestination,
                System.out)).isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.readString(existingReport)).isEqualTo("existing");
    }

    @Test
    void neverOverwritesAnExistingReportAndRejectsBackupExtensions() throws Exception {
        Path source = temporaryDirectory.resolve("source.dat");
        Path existing = temporaryDirectory.resolve("existing.json");
        Files.writeString(source, "source");
        Files.writeString(existing, "existing");
        var writer = new SafeReportWriter(JsonMapper.builder().build());

        assertThatThrownBy(() -> writer.write(
                Map.of("result", "safe"), source, existing, System.out))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(Files.readString(existing)).isEqualTo("existing");
        assertThatThrownBy(() -> writer.prevalidate(
                source, temporaryDirectory.resolve("report.dump"), null))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> writer.prevalidate(
                source, temporaryDirectory.resolve("report.dump.partial"), null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void prevalidationRejectsReportsInsideTheBackupDirectory() throws Exception {
        Path source = temporaryDirectory.resolve("source.dat");
        Path backupDirectory = Files.createDirectory(temporaryDirectory.resolve("backups"));
        Files.writeString(source, "source");
        var writer = new SafeReportWriter(JsonMapper.builder().build());

        assertThatThrownBy(() -> writer.prevalidate(
                source,
                backupDirectory.resolve("report.json"),
                backupDirectory)).isInstanceOf(IllegalArgumentException.class);
    }
}
