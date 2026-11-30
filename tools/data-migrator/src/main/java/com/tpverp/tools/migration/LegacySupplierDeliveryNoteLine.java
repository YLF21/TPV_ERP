package com.tpverp.tools.migration;

import java.math.BigDecimal;
import java.util.Optional;

record LegacySupplierDeliveryNoteLine(
        String documentId,
        Optional<String> productId,
        Optional<String> barcode,
        Optional<String> name,
        BigDecimal quantity,
        BigDecimal unitPrice,
        BigDecimal discountPercent,
        BigDecimal vatPercent,
        BigDecimal surchargePercent,
        BigDecimal costPrice,
        long position) implements LegacyHistoricalDocumentLine {

    @Override
    public HistoricalDocumentEntityCode entityCode() {
        return HistoricalDocumentEntityCode.SUPPLIER_DELIVERY_NOTE_LINE;
    }
}
