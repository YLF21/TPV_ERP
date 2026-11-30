package com.tpverp.tools.migration;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Map;
import org.junit.jupiter.api.Test;

class ConservativeMigrationPolicyAnalyzerTest {

    @Test
    void blocksAmbiguousOperationalRowsAndKeepsApprovedWarningsAggregateOnly() {
        var master = new MasterDataDryRunReport(Map.of(), Map.of(
                MasterDataFindingCode.CUSTOMER_FISCAL_IDENTIFIER_MISSING, 1L,
                MasterDataFindingCode.SUPPLIER_FISCAL_IDENTIFIER_MISSING, 1L,
                MasterDataFindingCode.PRODUCT_IDENTIFIER_COLLISION_PRODUCT, 2L,
                MasterDataFindingCode.PRODUCT_SHARED_BARCODE_OMITTED_PRODUCT, 3L,
                MasterDataFindingCode.STOCK_PRODUCT_NOT_FOUND, 1L,
                MasterDataFindingCode.STOCK_NEGATIVE, 1L));
        var operational = new OperationalStateDryRunReport(Map.of(), Map.of(
                OperationalStateFindingCode.VOUCHER_UNUSED_ACTIVE_DUPLICATE_LOCALIZER, 22L,
                OperationalStateFindingCode.VOUCHER_DOCUMENT_NUMBER_INVALID, 1L,
                OperationalStateFindingCode.VOUCHER_DOCUMENT_NUMBER_DUPLICATE, 2L,
                OperationalStateFindingCode.VOUCHER_UNUSED_EXPIRY_DATE_MISSING, 2L), Map.of());

        ConservativeMigrationPolicyReport report = new ConservativeMigrationPolicyAnalyzer()
                .analyzeReports(master, operational);

        org.junit.jupiter.api.Assertions.assertFalse(report.accepted());
        assertEquals(7, report.blockingRows());
        assertEquals(1, report.count(
                MigrationPolicyFindingCode.CUSTOMER_FISCAL_IDENTIFIER_MISSING));
        assertEquals(1, report.count(
                MigrationPolicyFindingCode.SUPPLIER_FISCAL_IDENTIFIER_MISSING));
        assertEquals(2, report.count(
                MigrationPolicyFindingCode.PRODUCT_IDENTIFIER_COLLISION));
        assertEquals(3, report.count(
                MigrationPolicyFindingCode.SHARED_BARCODE_OMITTED));
        assertEquals(1, report.count(MigrationPolicyFindingCode.VOUCHER_DOCUMENT_NUMBER_INVALID));
        assertEquals(2, report.count(MigrationPolicyFindingCode.VOUCHER_DOCUMENT_NUMBER_DUPLICATE));
        assertEquals(1, report.count(MigrationPolicyFindingCode.ORPHAN_STOCK_EXCLUDED));
        assertEquals(1, report.count(MigrationPolicyFindingCode.NEGATIVE_STOCK_PRESERVED));
        assertEquals(2, report.count(
                MigrationPolicyFindingCode.ACTIVE_VOUCHER_WITHOUT_EXPIRY_PRESERVED));
    }
}
