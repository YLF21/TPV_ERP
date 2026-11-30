package com.tpverp.tools.migration.application;

import com.tpverp.tools.migration.MigrationResolutionValidator;
import com.tpverp.tools.migration.resolution.MigrationResolutionFileReader;
import com.tpverp.tools.migration.resolution.MigrationResolutionSealService;
import com.tpverp.tools.migration.resolution.SealedMigrationResolution;
import java.nio.file.Path;

public final class SealMigrationResolutionUseCase {

    private final AnalyzeBackupUseCase analyze;
    private final MigrationResolutionFileReader reader;
    private final MigrationResolutionValidator validator;
    private final MigrationResolutionSealService seals;

    public SealMigrationResolutionUseCase(
            AnalyzeBackupUseCase analyze,
            MigrationResolutionFileReader reader,
            MigrationResolutionValidator validator,
            MigrationResolutionSealService seals) {
        this.analyze = analyze;
        this.reader = reader;
        this.validator = validator;
        this.seals = seals;
    }

    public SealedMigrationResolution execute(Path source, Path templatePath) {
        var analysis = analyze.execute(source);
        if (analysis.blockingMalformedRows() > 0) {
            throw new IllegalArgumentException("RESOLUTION_SOURCE_STRUCTURE_BLOCKED");
        }
        var supplied = reader.readTemplate(source, templatePath);
        var validated = validator.validate(source, analysis.sha256(), supplied);
        return seals.seal(validated);
    }
}
