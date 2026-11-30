package com.tpverp.backend.migration.history;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class MigrationHistoryFilterTest {

    @Test
    void normalizesBlankAndSurroundingWhitespace() {
        var filter = new MigrationHistoryFilter(null, null, null, "  Cliente  ", "   ");

        assertThat(filter.query()).isEqualTo("Cliente");
        assertThat(filter.productQuery()).isNull();
    }

    @Test
    void rejectsPathologicalSearchLengths() {
        assertThatThrownBy(() -> new MigrationHistoryFilter(
                        null, null, null, "x".repeat(201), null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("migration.history.error.query_too_long");
        assertThatThrownBy(() -> new MigrationHistoryFilter(
                        null, null, null, null, "x".repeat(256)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("migration.history.error.product_query_too_long");
    }

    @Test
    void rejectsAnInvertedDateRange() {
        assertThatThrownBy(() -> new MigrationHistoryFilter(
                        null,
                        LocalDate.of(2026, 8, 12),
                        LocalDate.of(2026, 8, 11),
                        null,
                        null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("migration.history.error.invalid_date_range");
    }
}
