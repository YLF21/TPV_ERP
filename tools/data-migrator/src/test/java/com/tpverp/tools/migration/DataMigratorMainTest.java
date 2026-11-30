package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import com.tpverp.tools.migration.application.AnalyzeBackupUseCase;
import com.tpverp.tools.migration.application.PreflightMigrationUseCase;
import com.tpverp.tools.migration.cli.MigrationCommandExecutor;
import com.tpverp.tools.migration.report.SafeReportWriter;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;
import static org.mockito.Mockito.mock;

class DataMigratorMainTest {

    @Test
    void errorOutputDoesNotExposeTheSelectedSourceName() {
        var standardOutput = new ByteArrayOutputStream();
        var errorOutput = new ByteArrayOutputStream();

        var executor = new MigrationCommandExecutor(
                new AnalyzeBackupUseCase(new LegacyArchiveAnalyzer()),
                mock(PreflightMigrationUseCase.class),
                new SafeReportWriter(JsonMapper.builder().build()));

        int exitCode = executor.execute(
                new String[]{"analizar", "private-source-name.BHB"},
                new PrintStream(standardOutput, true, StandardCharsets.UTF_8),
                new PrintStream(errorOutput, true, StandardCharsets.UTF_8));

        String error = errorOutput.toString(StandardCharsets.UTF_8);
        assertEquals(1, exitCode);
        assertFalse(error.contains("private-source-name"));
        assertFalse(error.contains(".BHB"));
    }
}
