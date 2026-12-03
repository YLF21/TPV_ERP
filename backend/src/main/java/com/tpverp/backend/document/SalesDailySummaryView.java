package com.tpverp.backend.document;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record SalesDailySummaryView(
        UUID storeId,
        String companyName,
        String storeCode,
        LocalDate date,
        BigDecimal netSalesTotal,
        List<PaymentTotalView> paymentMethods,
        ActivityCountsView counts,
        List<UserSummaryView> users,
        DailyOperationsSupplement operations,
        LocalDate currentDate,
        MigratedSales migratedSales) {

    public SalesDailySummaryView(UUID storeId, String companyName, String storeCode, LocalDate date,
            BigDecimal netSalesTotal, List<PaymentTotalView> paymentMethods, ActivityCountsView counts,
            List<UserSummaryView> users, DailyOperationsSupplement operations, LocalDate currentDate) {
        this(storeId, companyName, storeCode, date, netSalesTotal, paymentMethods, counts, users,
                operations, currentDate, null);
    }

    /** Commercial activity only: the source did not supply the associated cash movements. */
    public record MigratedSales(BigDecimal total, long sales, long returns, long cancelled) {}

    SalesDailySummaryView withMigratedSales(MigratedSales historic) {
        if (historic == null || (historic.sales() == 0 && historic.returns() == 0 && historic.cancelled() == 0
                && historic.total().signum() == 0)) return this;
        var combined = new ActivityCountsView(counts.sales() + historic.sales(),
                counts.returns() + historic.returns(), counts.cancelled() + historic.cancelled(), counts.pending());
        return new SalesDailySummaryView(storeId, companyName, storeCode, date, netSalesTotal.add(historic.total()),
                paymentMethods, combined, users, operations, currentDate, historic);
    }

    public SalesDailySummaryView(
            UUID storeId,
            String companyName,
            String storeCode,
            LocalDate date,
            BigDecimal netSalesTotal,
            List<PaymentTotalView> paymentMethods,
            ActivityCountsView counts,
            List<UserSummaryView> users) {
        this(storeId, companyName, storeCode, date, netSalesTotal, paymentMethods, counts, users, null, null);
    }

    public record PaymentTotalView(
            SalesActivityPaymentMethod method,
            long operationCount,
            BigDecimal amount) {
    }

    public record ActivityCountsView(
            long sales,
            long returns,
            long cancelled,
            long pending) {
    }

    public record UserSummaryView(
            UUID userId,
            String userName,
            BigDecimal netSalesTotal,
            List<PaymentTotalView> paymentMethods,
            ActivityCountsView counts) {
    }
}
