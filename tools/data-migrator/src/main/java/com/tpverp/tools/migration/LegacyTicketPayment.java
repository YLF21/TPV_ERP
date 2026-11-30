package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

record LegacyTicketPayment(
        String documentId,
        Optional<LocalDate> date,
        BigDecimal amount,
        Optional<String> paymentMethodCode,
        boolean blocked) {
}
