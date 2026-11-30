package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

record LegacyTicket(
        String id,
        Optional<LocalDate> date,
        Optional<String> thirdPartyId,
        BigDecimal total,
        BigDecimal declaredPaymentTotal,
        long declaredLineCount,
        Optional<String> originType,
        Optional<String> originId,
        Optional<String> destinationType,
        Optional<String> destinationId,
        boolean cancelled) implements LegacyHistoricalDocument {

    @Override
    public HistoricalDocumentEntityCode entityCode() {
        return HistoricalDocumentEntityCode.TICKET;
    }
}
