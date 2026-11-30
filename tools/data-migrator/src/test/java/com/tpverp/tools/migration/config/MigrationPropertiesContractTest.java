package com.tpverp.tools.migration.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

class MigrationPropertiesContractTest {
    @Test
    void defaultExpectedSchemaVersionMatchesApplicationConfiguration() throws Exception {
        int expected = new MigrationProperties().getExpectedSchemaVersion();
        String application = Files.readString(Path.of("src/main/resources/application.yml"), StandardCharsets.UTF_8);

        assertThat(expected).isEqualTo(309);
        assertThat(application).containsPattern("(?m)^    expected-schema-version: " + expected + "$");
    }
}
