package com.tpverp.backend.document;

import static org.assertj.core.api.Assertions.assertThat;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SalesDailyMigratedSummaryTest {
    @Test
    void addsHistoricalBusinessButPreservesNativeCashUsersAndOutstandingDebt() {
        var counts = new SalesDailySummaryView.ActivityCountsView(1, 0, 0, 1);
        var nativeSales = new SalesDailySummaryView(UUID.randomUUID(), "Test", "Test", LocalDate.of(2026, 8, 3),
                new BigDecimal("15.00"), List.of(), counts, List.of());
        var mixed = nativeSales.withMigratedSales(new SalesDailySummaryView.MigratedSales(
                new BigDecimal("10.55"), 3, 1, 2));
        assertThat(mixed.netSalesTotal()).isEqualByComparingTo("25.55");
        assertThat(mixed.counts()).isEqualTo(new SalesDailySummaryView.ActivityCountsView(4, 1, 2, 1));
        assertThat(mixed.paymentMethods()).isSameAs(nativeSales.paymentMethods());
        assertThat(mixed.users()).isSameAs(nativeSales.users());
        assertThat(mixed.operations()).isSameAs(nativeSales.operations());
        assertThat(mixed.migratedSales().total()).isEqualByComparingTo("10.55");
        assertThat(nativeSales.withMigratedSales(new SalesDailySummaryView.MigratedSales(BigDecimal.ZERO, 0, 0, 0)))
                .isSameAs(nativeSales);
    }
}
