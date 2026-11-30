package com.tpverp.backend.migration.history;

import java.math.BigDecimal;
import java.time.LocalDate;

record MigrationHistoryExportLine(
        MigrationHistoryCategory category,
        String documentNumber,
        LocalDate date,
        String partyName,
        BigDecimal documentTotal,
        int position,
        String productCode,
        String productName,
        BigDecimal quantity,
        BigDecimal lineTotal,
        String sourceJson) {
    MigrationHistoryExportLine(MigrationHistoryCategory category,String documentNumber,LocalDate date,
            String partyName,BigDecimal documentTotal,int position,String productCode,String productName,
            BigDecimal quantity,BigDecimal lineTotal) {
        this(category,documentNumber,date,partyName,documentTotal,position,productCode,productName,quantity,lineTotal,null);
    }
}
