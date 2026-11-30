package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Optional;

sealed interface LegacyHistoricalDocument permits LegacyTicket, LegacySalesInvoice,
        LegacySalesDeliveryNote, LegacyExtraDocument, LegacySupplierDeliveryNote {

    HistoricalDocumentEntityCode entityCode();

    String id();

    Optional<LocalDate> date();

    Optional<String> thirdPartyId();

    BigDecimal total();

    long declaredLineCount();

    Optional<String> originType();

    Optional<String> originId();

    Optional<String> destinationType();

    Optional<String> destinationId();

    boolean cancelled();
}
