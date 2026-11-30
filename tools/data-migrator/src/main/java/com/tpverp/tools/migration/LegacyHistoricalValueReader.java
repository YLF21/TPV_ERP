package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.Optional;

final class LegacyHistoricalValueReader {

    private final LegacyBackupRow row;

    private LegacyHistoricalValueReader(LegacyBackupRow row) {
        this.row = row;
    }

    static LegacyHistoricalValueReader forTable(LegacyBackupRow row, String expectedTable) {
        if (row == null || !expectedTable.equals(row.table())) {
            throw invalid("HISTORICAL_ROW_ENTITY_INVALID");
        }
        return new LegacyHistoricalValueReader(row);
    }

    String requiredId(String column) {
        return requiredString(column, "HISTORICAL_ID_MISSING");
    }

    Optional<String> optionalId(String column) {
        return optionalText(column);
    }

    Optional<String> optionalNonZeroId(String column) {
        return optionalId(column).filter(value -> !value.matches("0+"));
    }

    Optional<String> optionalText(String column) {
        String value = value(column);
        return value == null || value.isBlank()
                ? Optional.empty()
                : Optional.of(value.strip());
    }

    BigDecimal decimal(String column) {
        String value = requiredString(column, "HISTORICAL_DECIMAL_MISSING");
        try {
            return new BigDecimal(value);
        } catch (NumberFormatException exception) {
            throw invalid("HISTORICAL_DECIMAL_INVALID");
        }
    }

    long nonNegativeLong(String column) {
        String value = requiredString(column, "HISTORICAL_INTEGER_MISSING");
        try {
            long result = Long.parseLong(value);
            if (result < 0) {
                throw invalid("HISTORICAL_INTEGER_INVALID");
            }
            return result;
        } catch (NumberFormatException exception) {
            throw invalid("HISTORICAL_INTEGER_INVALID");
        }
    }

    boolean bool(String column) {
        return switch (requiredString(column, "HISTORICAL_BOOLEAN_MISSING")) {
            case "0" -> false;
            case "1", "-1" -> true;
            default -> throw invalid("HISTORICAL_BOOLEAN_INVALID");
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
            throw invalid("HISTORICAL_DATE_INVALID");
        }
    }

    private String requiredString(String column, String missingCode) {
        String value = value(column);
        if (value == null || value.isBlank()) {
            throw invalid(missingCode);
        }
        return value.strip();
    }

    private String value(String column) {
        if (!row.hasColumn(column)) {
            throw invalid("HISTORICAL_COLUMN_MISSING");
        }
        return row.value(column);
    }

    private static IllegalArgumentException invalid(String safeCode) {
        return new IllegalArgumentException(safeCode);
    }
}
