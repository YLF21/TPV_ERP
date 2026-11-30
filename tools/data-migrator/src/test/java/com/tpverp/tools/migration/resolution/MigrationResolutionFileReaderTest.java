package com.tpverp.tools.migration.resolution;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import tools.jackson.databind.json.JsonMapper;

class MigrationResolutionFileReaderTest {

    @TempDir
    Path temporaryDirectory;

    @Test
    void readsOnlyARegularBoundedTemplateDifferentFromTheSource() throws Exception {
        var mapper = JsonMapper.builder().build();
        var reader = new MigrationResolutionFileReader(mapper);
        Path source = temporaryDirectory.resolve("source.dat");
        Path input = temporaryDirectory.resolve("template.json");
        Files.writeString(source, "source");
        var template = new MigrationResolutionTemplate(
                MigrationResolutionTemplate.FORMAT,
                "A".repeat(64),
                "2026-08-20T00:00:00Z",
                true,
                List.of(),
                List.of(),
                List.of());
        mapper.writerWithDefaultPrettyPrinter().writeValue(input.toFile(), template);

        assertThat(reader.readTemplate(source, input)).isEqualTo(template);
        assertThatThrownBy(() -> reader.readTemplate(source, source))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RESOLUTION_INPUT_INVALID");
        assertThatThrownBy(() -> reader.readTemplate(source, temporaryDirectory))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RESOLUTION_INPUT_INVALID");
    }

    @Test
    void rejectsMalformedOrUnknownTemplateFields() throws Exception {
        var reader = new MigrationResolutionFileReader(JsonMapper.builder().build());
        Path source = temporaryDirectory.resolve("source.dat");
        Path malformed = temporaryDirectory.resolve("malformed.json");
        Path unknown = temporaryDirectory.resolve("unknown.json");
        Files.writeString(source, "source");
        Files.writeString(malformed, "not-json");
        Files.writeString(unknown, """
                {
                  "format":"MIGRACION_DATOS_RESOLUCION_V1",
                  "sourceSha256":"%s",
                  "generatedAt":"2026-08-20T00:00:00Z",
                  "sensitive":true,
                  "parties":[],
                  "productIdentifiers":[],
                  "vouchers":[],
                  "unexpected":"rejected"
                }
                """.formatted("A".repeat(64)));

        assertThatThrownBy(() -> reader.readTemplate(source, malformed))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RESOLUTION_TEMPLATE_READ_FAILED");
        assertThatThrownBy(() -> reader.readTemplate(source, unknown))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("RESOLUTION_TEMPLATE_READ_FAILED");
    }
}
