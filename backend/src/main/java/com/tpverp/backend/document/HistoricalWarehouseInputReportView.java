package com.tpverp.backend.document;

import com.tpverp.backend.inventory.WarehouseInputDocumentType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Read-only source facts, never an operational warehouse input. */
public record HistoricalWarehouseInputReportView(
        UUID id, WarehouseInputDocumentType documentType, String number, LocalDate date,
        String status, long lineCount, BigDecimal quantity, BigDecimal baseTotal,
        BigDecimal taxTotal, BigDecimal total, boolean includedInTotals) {
}
