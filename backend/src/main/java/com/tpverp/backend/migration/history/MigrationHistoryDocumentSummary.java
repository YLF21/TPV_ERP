package com.tpverp.backend.migration.history;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

public record MigrationHistoryDocumentSummary(
        UUID id,
        MigrationHistoryCategory category,
        String number,
        LocalDate date,
        String partyName,
        @com.fasterxml.jackson.annotation.JsonFormat(shape = com.fasterxml.jackson.annotation.JsonFormat.Shape.STRING)
        BigDecimal total,
        boolean cancelled) {
}
