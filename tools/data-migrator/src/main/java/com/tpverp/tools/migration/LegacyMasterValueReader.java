package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Optional;

final class LegacyMasterValueReader {

    private final LegacyBackupRow row;

    private LegacyMasterValueReader(LegacyBackupRow row) {
        this.row = row;
    }

    static LegacyMasterValueReader forTable(LegacyBackupRow row, String expectedTable) {
        if (row == null || !expectedTable.equals(row.table())) {
            throw invalid("MASTER_ROW_ENTITY_INVALID");
        }
        return new LegacyMasterValueReader(row);
    }

    String requiredString(String column) {
        String value = value(column);
        if (value == null || value.isBlank()) {
            throw invalid("MASTER_REQUIRED_VALUE_MISSING");
        }
        return value.strip();
    }

    Optional<String> optionalText(String column) {
        String value = value(column);
        return value == null || value.isBlank()
                ? Optional.empty()
                : Optional.of(value.strip());
    }

    Optional<String> optionalId(String column) {
        return optionalText(column);
    }

    Optional<String> optionalNonZeroId(String column) {
        return optionalId(column).filter(value -> !"0".equals(value));
    }

    BigDecimal decimal(String column) {
        String value = requiredString(column);
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException exception) {
            throw invalid("MASTER_DECIMAL_INVALID");
        }
    }

    int integer(String column) {
        String value = requiredString(column);
        try {
            return Integer.parseInt(value);
        } catch (NumberFormatException exception) {
            throw invalid("MASTER_INTEGER_INVALID");
        }
    }

    boolean bool(String column) {
        return switch (requiredString(column)) {
            case "0" -> false;
            // Both encodings occur in valid legacy rows.
            case "1", "-1" -> true;
            default -> throw invalid("MASTER_BOOLEAN_INVALID");
        };
    }

    Optional<LocalDate> optionalDate(String column) {
        String value = value(column);
        if (value == null) {
            return Optional.empty();
        }
        String normalized = value.strip();
        if (normalized.isEmpty() || "0000-00-00".equals(normalized)) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.parse(normalized));
        } catch (DateTimeParseException exception) {
            throw invalid("MASTER_DATE_INVALID");
        }
    }

    private String value(String column) {
        if (!row.hasColumn(column)) {
            throw invalid("MASTER_COLUMN_MISSING");
        }
        return row.value(column);
    }

    private static IllegalArgumentException invalid(String safeCode) {
        return new IllegalArgumentException(safeCode);
    }
}
