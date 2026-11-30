package com.tpverp.backend.migration.history;

import java.util.List;

public record MigrationHistoryDocumentDetail(
        MigrationHistoryDocumentSummary document,
        List<MigrationHistoryLine> lines,
        tools.jackson.databind.JsonNode taxes,
        tools.jackson.databind.JsonNode source) {

    public MigrationHistoryDocumentDetail(MigrationHistoryDocumentSummary document,List<MigrationHistoryLine> lines) {
        this(document,lines,null,null);
    }

    public MigrationHistoryDocumentDetail {
        lines = List.copyOf(lines);
    }
}
