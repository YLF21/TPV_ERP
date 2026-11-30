package com.tpverp.backend.migration.history;

record MigrationHistoryTaxExportRow(String documentNumber,java.time.LocalDate date,
        tools.jackson.databind.JsonNode values) {}
