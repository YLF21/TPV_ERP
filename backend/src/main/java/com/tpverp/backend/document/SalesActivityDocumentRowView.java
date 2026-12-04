package com.tpverp.backend.document;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

public record SalesActivityDocumentRowView(
        UUID id,
        LocalDate date,
        Instant occurredAt,
        String ticketNumber,
        String invoiceNumber,
        UUID userId,
        String userName,
        List<String> paymentMethods,
        SalesActivityKind kind,
        DocumentStatus status,
        BigDecimal total,
        boolean includedInAggregates) {

    public SalesActivityDocumentRowView(UUID id, LocalDate date, Instant occurredAt,
            String ticketNumber, String invoiceNumber, UUID userId, String userName,
            List<String> paymentMethods, SalesActivityKind kind, DocumentStatus status,
            BigDecimal total) {
        this(id, date, occurredAt, ticketNumber, invoiceNumber, userId, userName,
                paymentMethods, kind, status, total, status != DocumentStatus.ANULADO);
    }

    public BigDecimal aggregateTotal() {
        return includedInAggregates ? total : Money.euros(BigDecimal.ZERO);
    }

    public enum SalesActivityKind {
        SALE,
        RETURN,
        CANCELLED
    }
}
