package com.tpverp.backend.document;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Read-only projection. Historical rows must never be materialized as operational entities. */
public record HistoricalReportDocument(UUID id, CommercialDocumentType type, String number,
        LocalDate date, BigDecimal base, BigDecimal tax, BigDecimal total, BigDecimal discount,
        UUID customerId, String customerCode, String customerName, Instant occurredAt, int lineCount,
        boolean includedInTotals) {

    static HistoricalReportDocument from(ResultSet row, int index) throws SQLException {
        return new HistoricalReportDocument(row.getObject("id", UUID.class),
                CommercialDocumentType.valueOf(row.getString("tipo")), row.getString("original_number"),
                row.getObject("fecha", LocalDate.class), row.getBigDecimal("base_total"),
                row.getBigDecimal("impuesto_total"), row.getBigDecimal("total"),
                null, row.getObject("cliente_id", UUID.class),
                row.getString("customer_code"), row.getString("original_customer_name"),
                null, row.getInt("line_count"), row.getBoolean("included_in_totals"));
    }

    TicketReportView ticketView() {
        return new TicketReportView(id, type, DocumentStatus.HISTORICO, number, date, base, tax,
                total, includedInTotals ? total : BigDecimal.ZERO, discount, null, customerId, customerCode, customerName,
                null, "", null, "", occurredAt, List.of(), List.of(), "",
                TicketReportLifecycleStatus.HISTORICO, "");
    }

    DocumentReportView documentView() {
        return new DocumentReportView(id, type, DocumentStatus.HISTORICO, number, number,
                date, null, base, tax, total, null, discount, null, "", false,
                customerId, customerCode, customerName, null, "", "", null, "", null, "", null, "",
                occurredAt, lineCount, List.of(), "");
    }
}
