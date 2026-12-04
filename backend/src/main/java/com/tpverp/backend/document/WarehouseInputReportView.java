package com.tpverp.backend.document;

import com.tpverp.backend.inventory.WarehouseInputView;

public record WarehouseInputReportView(
        WarehouseInputView document,
        String supplierCode,
        String supplierName,
        String warehouseName,
        String reportOrigin,
        HistoricalWarehouseInputReportView historicalDocument) {

    public WarehouseInputReportView(WarehouseInputView document, String supplierCode,
            String supplierName, String warehouseName) {
        this(document, supplierCode, supplierName, warehouseName, "NATIVE", null);
    }
}
