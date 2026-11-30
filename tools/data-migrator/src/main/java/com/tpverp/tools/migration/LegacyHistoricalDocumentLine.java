package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.Optional;

sealed interface LegacyHistoricalDocumentLine permits LegacyTicketLine, LegacySalesInvoiceLine,
        LegacySalesDeliveryNoteLine, LegacyExtraDocumentLine, LegacySupplierDeliveryNoteLine {

    HistoricalDocumentEntityCode entityCode();

    String documentId();

    Optional<String> productId();

    Optional<String> barcode();

    Optional<String> name();

    BigDecimal quantity();

    BigDecimal unitPrice();

    BigDecimal discountPercent();

    BigDecimal vatPercent();

    BigDecimal surchargePercent();

    BigDecimal costPrice();

    long position();

    default BigDecimal discountedTotal() {
        return unitPrice()
                .multiply(quantity())
                .multiply(BigDecimal.valueOf(100).subtract(discountPercent()))
                .divide(BigDecimal.valueOf(100));
    }
}
