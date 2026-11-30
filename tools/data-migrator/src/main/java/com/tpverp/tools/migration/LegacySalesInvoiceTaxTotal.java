package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

record LegacySalesInvoiceTaxTotal(
        String documentId,
        Optional<LocalDate> date,
        BigDecimal vatPercent,
        BigDecimal surchargePercent,
        BigDecimal taxableBase,
        BigDecimal vatAmount,
        BigDecimal surchargeAmount,
        BigDecimal subtotal) {
}
