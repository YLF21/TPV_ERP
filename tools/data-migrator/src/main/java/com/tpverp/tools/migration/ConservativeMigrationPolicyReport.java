package com.tpverp.tools.migration;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Aggregate-only policy result. It cannot carry source paths, business values,
 * identifiers or personal data.
 */
public record ConservativeMigrationPolicyReport(
        Map<MigrationPolicyFindingCode, Finding> findings) {

    public ConservativeMigrationPolicyReport {
        if (findings == null) {
            throw new IllegalArgumentException("MIGRATION_POLICY_FINDINGS_REQUIRED");
        }
        var normalized = new EnumMap<MigrationPolicyFindingCode, Finding>(
                MigrationPolicyFindingCode.class);
        for (MigrationPolicyFindingCode code : MigrationPolicyFindingCode.values()) {
            Finding supplied = findings.get(code);
            normalized.put(code, supplied == null
                    ? new Finding(expectedSeverity(code), 0)
                    : validate(code, supplied));
        }
        findings = Collections.unmodifiableMap(normalized);
    }

    public boolean accepted() {
        return blockingRows() == 0;
    }

    public long blockingRows() {
        return findings.values().stream()
                .filter(finding -> finding.severity() == MigrationPolicySeverity.BLOCKING)
                .mapToLong(Finding::affectedRows)
                .sum();
    }

    public long count(MigrationPolicyFindingCode code) {
        return findings.get(code).affectedRows();
    }

    public static ConservativeMigrationPolicyReport acceptedEmpty() {
        return new ConservativeMigrationPolicyReport(Map.of());
    }

    public record Finding(MigrationPolicySeverity severity, long affectedRows) {

        public Finding {
            if (severity == null || affectedRows < 0) {
                throw new IllegalArgumentException("MIGRATION_POLICY_FINDING_INVALID");
            }
        }
    }

    static MigrationPolicySeverity expectedSeverity(MigrationPolicyFindingCode code) {
        return switch (code) {
            case CUSTOMER_FISCAL_IDENTIFIER_DUPLICATE,
                    SUPPLIER_FISCAL_IDENTIFIER_DUPLICATE,
                    PRODUCT_IDENTIFIER_COLLISION,
                    VOUCHER_DOCUMENT_NUMBER_INVALID,
                    VOUCHER_DOCUMENT_NUMBER_DUPLICATE -> MigrationPolicySeverity.BLOCKING;
            case CUSTOMER_FISCAL_IDENTIFIER_MISSING,
                    SUPPLIER_FISCAL_IDENTIFIER_MISSING,
                    ORPHAN_STOCK_EXCLUDED,
                    NEGATIVE_STOCK_PRESERVED,
                    PRODUCT_PRICE_CENT_ROUNDING,
                    REDUNDANT_BARCODE_OMITTED,
                    SHARED_BARCODE_OMITTED,
                    ACTIVE_VOUCHER_WITHOUT_EXPIRY_PRESERVED -> MigrationPolicySeverity.WARNING;
        };
    }

    private static Finding validate(MigrationPolicyFindingCode code, Finding finding) {
        if (finding.severity() != expectedSeverity(code)) {
            throw new IllegalArgumentException("MIGRATION_POLICY_SEVERITY_INVALID");
        }
        return finding;
    }
}
