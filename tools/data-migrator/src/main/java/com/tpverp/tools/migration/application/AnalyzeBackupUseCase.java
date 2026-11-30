package com.tpverp.tools.migration.application;

import com.tpverp.tools.migration.LegacyArchiveAnalyzer;
import com.tpverp.tools.migration.MigrationAnalysisReport;
import java.nio.file.Path;

public final class AnalyzeBackupUseCase {

    private final LegacyArchiveAnalyzer analyzer;

    public AnalyzeBackupUseCase(LegacyArchiveAnalyzer analyzer) {
        this.analyzer = analyzer;
    }

    public MigrationAnalysisReport execute(Path source) {
        return analyzer.analyze(source);
    }
}
