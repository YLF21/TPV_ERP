package com.tpverp.tools.migration;

import java.nio.file.Path;
import java.util.EnumMap;

/** Applies the approved conservative policy without returning source values. */
public final class ConservativeMigrationPolicyAnalyzer {

    private final MasterDataDryRunAnalyzer masters;
    private final OperationalStateDryRunAnalyzer operationalState;

    public ConservativeMigrationPolicyAnalyzer() {
        this(new MasterDataDryRunAnalyzer(), new OperationalStateDryRunAnalyzer());
    }

    ConservativeMigrationPolicyAnalyzer(
            MasterDataDryRunAnalyzer masters,
            OperationalStateDryRunAnalyzer operationalState) {
        this.masters = masters;
        this.operationalState = operationalState;
    }

    public ConservativeMigrationPolicyReport analyze(Path archivePath) {
        MasterDataDryRunReport master = masters.analyze(archivePath);
        OperationalStateDryRunReport operational = operationalState.analyze(archivePath);
        return analyzeReports(master, operational);
    }

    ConservativeMigrationPolicyReport analyzeReports(
            MasterDataDryRunReport master,
            OperationalStateDryRunReport operational) {
        if (master == null || operational == null) {
            throw new IllegalArgumentException("MIGRATION_POLICY_REPORTS_REQUIRED");
        }
        var findings = new EnumMap<MigrationPolicyFindingCode,
                ConservativeMigrationPolicyReport.Finding>(MigrationPolicyFindingCode.class);

        put(findings, MigrationPolicyFindingCode.CUSTOMER_FISCAL_IDENTIFIER_MISSING,
                master.findingCount(MasterDataFindingCode.CUSTOMER_FISCAL_IDENTIFIER_MISSING));
        put(findings, MigrationPolicyFindingCode.CUSTOMER_FISCAL_IDENTIFIER_DUPLICATE,
                master.findingCount(MasterDataFindingCode
                        .CUSTOMER_FISCAL_IDENTIFIER_DUPLICATE_ROW));
        put(findings, MigrationPolicyFindingCode.SUPPLIER_FISCAL_IDENTIFIER_MISSING,
                master.findingCount(MasterDataFindingCode.SUPPLIER_FISCAL_IDENTIFIER_MISSING));
        put(findings, MigrationPolicyFindingCode.SUPPLIER_FISCAL_IDENTIFIER_DUPLICATE,
                master.findingCount(MasterDataFindingCode
                        .SUPPLIER_FISCAL_IDENTIFIER_DUPLICATE_ROW));
        put(findings, MigrationPolicyFindingCode.PRODUCT_IDENTIFIER_COLLISION,
                master.findingCount(MasterDataFindingCode.PRODUCT_IDENTIFIER_COLLISION_PRODUCT));
        put(findings, MigrationPolicyFindingCode.VOUCHER_DOCUMENT_NUMBER_INVALID,
                operational.findingCount(OperationalStateFindingCode.VOUCHER_DOCUMENT_NUMBER_INVALID));
        put(findings, MigrationPolicyFindingCode.VOUCHER_DOCUMENT_NUMBER_DUPLICATE,
                operational.findingCount(OperationalStateFindingCode.VOUCHER_DOCUMENT_NUMBER_DUPLICATE));
        put(findings, MigrationPolicyFindingCode.ORPHAN_STOCK_EXCLUDED,
                master.findingCount(MasterDataFindingCode.STOCK_PRODUCT_NOT_FOUND));
        put(findings, MigrationPolicyFindingCode.NEGATIVE_STOCK_PRESERVED,
                master.findingCount(MasterDataFindingCode.STOCK_NEGATIVE));
        put(findings, MigrationPolicyFindingCode.PRODUCT_PRICE_CENT_ROUNDING,
                master.findingCount(MasterDataFindingCode
                        .PRODUCT_PRICE_CENT_ROUNDING_REQUIRED));
        put(findings, MigrationPolicyFindingCode.REDUNDANT_BARCODE_OMITTED,
                master.findingCount(MasterDataFindingCode
                        .PRODUCT_REDUNDANT_BARCODE_EQUALS_CODE));
        put(findings, MigrationPolicyFindingCode.SHARED_BARCODE_OMITTED,
                master.findingCount(MasterDataFindingCode
                        .PRODUCT_SHARED_BARCODE_OMITTED_PRODUCT));
        put(findings, MigrationPolicyFindingCode.ACTIVE_VOUCHER_WITHOUT_EXPIRY_PRESERVED,
                operational.findingCount(OperationalStateFindingCode
                        .VOUCHER_UNUSED_EXPIRY_DATE_MISSING));
        return new ConservativeMigrationPolicyReport(findings);
    }

    private static void put(
            EnumMap<MigrationPolicyFindingCode,
                    ConservativeMigrationPolicyReport.Finding> findings,
            MigrationPolicyFindingCode code,
            long affectedRows) {
        findings.put(code, new ConservativeMigrationPolicyReport.Finding(
                ConservativeMigrationPolicyReport.expectedSeverity(code), affectedRows));
    }
}
